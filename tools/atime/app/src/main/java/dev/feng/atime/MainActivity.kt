// Copyright (c) 2026 Feng-chill
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.feng.atime

import android.app.Activity
import android.content.*
import android.graphics.*
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.StaticLayout
import android.text.TextPaint
import android.view.*
import android.widget.Toast
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.*
import kotlin.math.*

enum class Page { HOME, APP, SETTINGS, HELP, FILES }
val clockFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss",Locale.ROOT)
fun clock(t: Long, zone: ZoneId) = Instant.ofEpochMilli(t).atZone(zone).format(clockFormat)
class MainActivity : Activity() {
    lateinit var ui: Terminal
    val prefs by lazy { getSharedPreferences("options",MODE_PRIVATE) }
    var zh = false
    var day = LocalDate.now()
    var period = 1
    var app: Row? = null
    var stats = Stats()
    var busy = false
    var access = false
    var page = Page.HOME
    private var sequence = 0
    fun l(en: String, cn: String) = if (zh) cn else en
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        zh = prefs.getBoolean("zh",false)
        window.setDecorFitsSystemWindowsCompat()
        if (savedInstanceState != null) with(savedInstanceState) {
            day=LocalDate.ofEpochDay(getLong("day"))
            period=getInt("period",1)
            first=LocalDate.ofEpochDay(getLong("first"))
            last=LocalDate.ofEpochDay(getLong("last"))
            one=getBoolean("one")
            page=Page.entries[getInt("page")]
            getString("app")?.let { app=Row(it,getString("label") ?: it,0,0) }
            getString("transfer")?.let { pending=Export(it,first.toString(),last.toString(),if(one) app?.pkg else null) }
        }
        ui = Terminal(this)
        setContentView(ui)
        if (Build.VERSION.SDK_INT >= 33)
            onBackInvokedDispatcher.registerOnBackInvokedCallback(0) { back() }
    }
    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putLong("day",day.toEpochDay())
        out.putLong("first",first.toEpochDay())
        out.putLong("last",last.toEpochDay())
        out.putInt("period",period)
        out.putInt("page",page.ordinal)
        out.putBoolean("one",one)
        out.putString("app",app?.pkg)
        out.putString("label",app?.name)
        out.putString("transfer",pending?.format)
    }
    @Suppress("DEPRECATION")
    private fun Window.setDecorFitsSystemWindowsCompat() {
        if (Build.VERSION.SDK_INT >= 30) setDecorFitsSystemWindows(false)
        else decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }
    // Only Android 10–12 use this fallback. API 33+ uses the native dispatcher above.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Legacy Android")
    override fun onBackPressed() = back()
    fun back() {
        if (ui.closeCalendar()) return
        when(page) {
            Page.HOME -> finish()
            Page.HELP -> go(Page.SETTINGS)
            Page.FILES -> go(if (app == null) Page.HOME else Page.APP)
            else -> { app = null; go(Page.HOME); load(false) }
        }
    }
    fun go(to: Page) { page = to; ui.reset() }
    fun grant() {
        runCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS,Uri.parse("package:$packageName"))) }
            .recoverCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
            .onFailure { toast(l("Open Usage access in Settings","请在系统设置中打开使用情况访问权限")) }
    }
    fun toast(text: String) = Toast.makeText(this,text,Toast.LENGTH_SHORT).show()
    private var today = LocalDate.now()
    private val tick = object : Runnable {
        override fun run() {
            if (access && !busy && day == today && (page == Page.HOME || page == Page.APP)) {
                day = LocalDate.now()
                today = day
                load(true)
            }
            ui.postDelayed(this,60_000)
        }
    }
    override fun onPause() {
        ui.cancelDatePress()
        ui.removeCallbacks(tick)
        super.onPause()
    }
    override fun onResume() {
        super.onResume()
        if (day == today || day > LocalDate.now()) day = LocalDate.now()
        today = LocalDate.now()
        ui.postDelayed(tick,60_000)
        access = allowed()
        if (access) schedule()
        load(access)
    }
    fun load(collect: Boolean) {
        val ticket = ++sequence
        val end = day
        val length = period
        val pkg = app?.pkg
        busy = true
        ui.invalidate()
        worker.execute {
            val result = runCatching {
                Store(applicationContext).use {
                    if (collect) { it.collect(); it.autoBackup() }
                    it.read(end,length,pkg)
                }
            }
            runOnUiThread {
                if (ticket != sequence || isDestroyed) return@runOnUiThread
                busy = false
                result.onSuccess { stats = it }.onFailure {
                    android.util.Log.e("atime","update",it)
                    toast(l("Update failed","更新失败"))
                    if (collect) load(false)
                }
                ui.invalidate()
            }
        }
    }
    fun shift(d: Int) {
        val min = minOf(stats.oldest ?: LocalDate.now(),LocalDate.now())
        jump(day.plusDays(d.toLong()*period).coerceIn(min,LocalDate.now()))
    }
    fun jump(date: LocalDate) {
        day = date
        ui.reset()
        load(false)
    }
    fun select(r: Row) { app = r; go(Page.APP); load(false) }
    var first = day
    var last = day
    var one = false
    private var pending: Export? = null
    fun openFiles() {
        first = day.minusDays(period-1L)
        last = day
        one = app != null
        go(Page.FILES)
    }
    fun pick(start: Boolean) {
        val d=if(start) first else last
        android.app.DatePickerDialog(this,{ _, year, month, date ->
            val new=LocalDate.of(year,month+1,date)
            if (start) { first=new; last=maxOf(first,last) }
            else { last=new; first=minOf(first,last) }
            ui.invalidate()
        },d.year,d.monthValue-1,d.dayOfMonth).apply {
            datePicker.maxDate=System.currentTimeMillis()
        }.show()
    }
    @Suppress("DEPRECATION")
    fun file(type: String) {
        pending=Export(type,first.toString(),last.toString(),if(one) app?.pkg else null)
        val restore=type=="restore"
        val intent=Intent(if(restore) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type=when(type) {
            "csv" -> "text/csv"
            "restore" -> "*/*"
            else -> "application/octet-stream"
        }
        if (!restore) {
            val filename=when(type) {
                "auto" -> "atime-auto.db"
                "db" -> "atime-backup-${LocalDate.now()}.db"
                else -> "atime-$first-$last.$type"
            }
            intent.putExtra(Intent.EXTRA_TITLE,filename)
        }
        runCatching { startActivityForResult(intent,10) }.onFailure { toast(l("No file picker","找不到文件选择器")) }
    }
    fun stopAuto() {
        prefs.getString("auto",null)?.let { runCatching {
            contentResolver.releasePersistableUriPermission(Uri.parse(it),Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } }
        prefs.edit().remove("auto").remove("saved").remove("failed").apply()
        ui.invalidate()
    }
    @Deprecated("Native result API")
    override fun onActivityResult(requestCode: Int,resultCode: Int,data: Intent?) {
        val req=pending ?: return
        val uri=data?.data ?: return
        if (requestCode!=10 || resultCode!=RESULT_OK) return
        pending=null
        if (req.format=="restore") {
            android.app.AlertDialog.Builder(this).setTitle(l("Restore missing dates?","恢复缺失日期？"))
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(l("Restore","恢复")) { _,_ -> transfer(req,uri) }.show()
        } else transfer(req,uri)
    }
    private fun transfer(req: Export,uri: Uri) {
        toast(l("Working…","处理中…"))
        worker.execute {
            val message=runCatching {
                Store(applicationContext).use { db ->
                    when(req.format) {
                        "auto" -> {
                            contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                            db.snapshot(applicationContext,uri)
                            prefs.edit().putString("auto",uri.toString()).putString("saved",LocalDate.now().toString()).remove("failed").apply()
                            l("Daily backup enabled","每日备份已开启")
                        }
                        "restore" -> {
                            val count=db.restore(uri)
                            l("Restored $count days","已恢复 $count 天")
                        }
                        else -> { db.export(uri,req); l("Exported","导出成功") }
                    }
                }
            }.getOrElse { l("File operation failed","文件操作失败") }
            runOnUiThread { if (!isDestroyed) { toast(message); load(false) } }
        }
    }


}

class Terminal(context: Context): View(context) {
    private val a = context as MainActivity
    private val density = resources.displayMetrics.density
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val plain = Paint()
    private val bg = 0xff0b1017.toInt()
    private val fg = 0xffdbe6ef.toInt()
    private val dim = 0xff8c9fb2.toInt()
    private val muted = 0xff273545.toInt()
    private val green = 0xff72e4b0.toInt()
    private val cyan = 0xff74d8eb.toInt()
    private val blue = 0xff88b6fc.toInt()
    private val gold = 0xfff3c783.toInt()
    private val violet = 0xffc3a0fb.toInt()
    private lateinit var c: Canvas
    private var w = 0f
    private var h = 0f
    private var fs = 14f
    private var top = 0
    private var bottom = 0
    private var leftPad = 0
    private var rightPad = 0
    private var scroll = 0f
    private var limit = 0f
    private val hits = mutableListOf<Pair<RectF,()->Unit>>()
    private val l get() = a::l
    private val data get() = a.stats
    init {
        setBackgroundColor(bg)
        isFocusable = true
        setOnApplyWindowInsetsListener { _, i ->
            if (Build.VERSION.SDK_INT >= 30) {
                val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                top = s.top; bottom = s.bottom; leftPad = s.left; rightPad = s.right
            } else {
                @Suppress("DEPRECATION")
                run { top = i.systemWindowInsetTop; bottom = i.systemWindowInsetBottom; leftPad = i.systemWindowInsetLeft; rightPad = i.systemWindowInsetRight }
            }
            invalidate()
            i
        }
    }
    fun reset() { cancelDatePress(); selected = -1; scroll = 0f; limit = 0f; invalidate() }
    private fun hit(x: Float,y: Float,x2: Float,y2: Float,fn:()->Unit) {
        hits.add(RectF(x,y,x2,y2) to fn)
    }
    private fun rect(x: Float,y: Float,x2: Float,y2: Float,col: Int) {
        plain.color = col
        c.drawRect(x,y,x2,y2,plain)
    }
    private fun text(s: String,x: Float,y: Float,col: Int=fg,size: Float=fs,
                     align: Paint.Align=Paint.Align.LEFT,bold: Boolean=false,cap: Float=Float.MAX_VALUE) {
        ink.textSize=size; ink.color=col; ink.textAlign=align; ink.isFakeBoldText=bold
        val str = if (cap == Float.MAX_VALUE || ink.measureText(s) <= cap) s else
            s.take(ink.breakText(s,true,maxOf(0f,cap-ink.measureText("…")),null))+"…"
        c.drawText(str,x,y-(ink.ascent()+ink.descent())/2,ink)
    }
    private fun right(s:String,x:Float,y:Float,col:Int=fg,size:Float=fs) = text(s,x,y,col,size,Paint.Align.RIGHT)
    private fun mid(s:String,x:Float,y:Float,col:Int=fg,size:Float=fs) = text(s,x,y,col,size,Paint.Align.CENTER)
    private fun frame(y:Float,end:Float,title:String,col:Int,tag:String="",tagColor:Int=dim) {
        val line = (col and 0xffffff) or 0x98000000.toInt()
        val path = Path()
        path.addRoundRect(1.5f,y,w-1.5f,end,6f,6f,Path.Direction.CW)
        plain.style=Paint.Style.STROKE; plain.strokeWidth=1f; plain.color=line; plain.isAntiAlias=true
        c.drawPath(path,plain)
        plain.style=Paint.Style.FILL; plain.isAntiAlias=false
        ink.textSize=fs; ink.isFakeBoldText=true
        val tw = ink.measureText(title)
        rect(11f,y-3,w.coerceAtMost(21+tw),y+3,bg)
        text(title,16f,y,col,bold=true)
        if (tag.isNotBlank()) {
            ink.textSize=fs-1; ink.isFakeBoldText=false
            val len=ink.measureText(tag)
            if (len+tw+50 < w) {
                rect(w-21-len,y-3,w-11,y+3,bg)
                right(tag,w-16,y,tagColor,fs-1)
            }
        }
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        c = canvas
        val scale = minOf(density,(width-leftPad-rightPad)/306f)
        if (scale <= 0) return
        c.save()
        c.translate(leftPad.toFloat(),top.toFloat())
        c.scale(scale,scale)
        val full=(width-leftPad-rightPad)/scale
        w=minOf(810f,full-20f); h=(height-top-bottom)/scale
        c.translate((full-w)/2,0f)
        c.clipRect(-10f,0f,w+10f,h)
        fs = (w/24.6f).coerceIn(12f,16f)
        hits.clear()
        dateBox.setEmpty()
        plotBox.setEmpty()
        if (a.page == Page.HOME || a.page == Page.APP) dashboard() else menu()
        month?.let { calendar(it) }
        c.restore()
    }
    private fun dashboard() {
        val detail = a.page == Page.APP
        val app = a.app
        val today = LocalDate.now()
        val short = h < 510
        val tiny = h < 398
        if (detail) {
            text("< "+app?.name,3f,22f,green,fs+2,bold=true,cap=w-109)
            hit(0f,0f,w-92,44f) { a.back() }
        } else {
            text(">_",3f,22f,green,fs+3,bold=true)
            text("atime",31f,22f,fg,fs+3,bold=true)
        }
        val navWidth = minOf(64f,(w-100)/4)
        listOf(1,7,30).forEachIndexed { i, n ->
            val x = w-44-(3-i)*navWidth
            val s = n.toString()+l("d","天")
            if (!detail) {
                mid(if (a.period==n) "[$s]" else s,x+navWidth/2,22f,if(a.period==n) green else dim)
                hit(x,0f,x+navWidth,43f) { a.period=n; reset(); a.load(false) }
            }
        }
        right(if (a.busy) "..." else "[↻]",w-3,22f,cyan,fs+1)
        hit(w-44,0f,w,43f) { if (!a.access) a.grant() else if (!a.busy) a.load(true) }
        if (!a.access && data.oldest==null) {
            frame(55f,h-49,l("access","权限"),green)
            text("$ atime",18f,89f,dim)
            text(l("usage access: off","使用情况访问权限：关"),18f,119f,gold)
            text(l("[ grant access ]","[ 授予权限 ]"),18f,165f,green,fs+2,bold=true)
            hit(0f,135f,w,200f) { a.grant() }
            footer(false)
            return
        }
        val title = if (detail) l("usage","用时") else l("screen","屏幕")
        val tag = when {
            !a.access -> l("offline","离线")
            data.partial -> l("partial","部分数据")
            a.period>1 -> a.day.minusDays(a.period-1L).toString().takeLast(5)+".."+a.day.toString().takeLast(5)
            a.day==today -> l("today","今天")
            else -> if(a.zh) "星期"+"一二三四五六日"[a.day.dayOfWeek.value-1] else a.day.dayOfWeek.toString().take(3)
        }
        val readout = if (selected in data.bins.indices && (!tiny || w>540))
            chartReading(a.day, data.bins, data.recorded, selected) else null
        if (tiny && w>540) {
            c.save()
            val fullWidth=w
            c.translate(148f,0f)
            w-=337f
            graph(43f,72f,false,148f)
            w=fullWidth
            c.restore()
        }
        val base = if (tiny) 83f else if (short) 162f else min(294f,h*.35f)
        val y = if (tiny) 65f else if (short) 79f else 88f
        if (!tiny) {
            if (readout == null) frame(53f,base,title,green,tag)
            else frame(53f,base,title,green,readout.first+"  "+readout.second,gold)
        }
        val end=w-12
        val x = end-max(132f,fs*9.5f)
        val total = duration(data.total)
        val size = min(if(short) fs+5 else fs+12, (x-21)/(total.length*.61f))
        if (tiny && readout != null) {
            text(readout.first,3f,y-10,gold,fs-1)
            text(readout.second,3f,y+8,gold,fs+1,bold=true)
        } else text(total,if(tiny) 3f else 13f,y,fg,size,bold=true)
        text("‹",x,y,green,23f)
        mid(a.day.toString(),(x+end)/2,y,if(a.day==today) green else fg,fs)
        right("›",end,y,if (a.day==today) muted else green,23f)
        hit(x-15,y-21,x+22,y+21) { a.shift(-1) }
        dateBox.set(x+22,y-21,end-22,y+21)
        hits.add(dateBox to { a.jump(LocalDate.now()) })
        hit(end-22,y-21,w,y+21) { a.shift(1) }
        if (!tiny) graph(y+if(short) 18 else 27,base-26)
        val top = base+19
        val bottom = h-48
        val rows = if (detail) data.sessions.size else data.apps.size
        val label = if (detail) l("sessions","使用区间") else l("apps","应用")
        frame(top,bottom,"$label $rows",cyan,if (detail) app?.pkg.orEmpty() else l("screen time ↓","屏幕时长 ↓"))
        val header=top+23
        val pct=w>=332 && !detail
        val timeX=w-13
        val barEnd=timeX-fs*5.55f
        val barStart=if(pct) min(248f,w*.40f) else w*.425f
        val barRight=barEnd-if(pct) fs*3.5f else 3f
        if (detail) {
            text(if(a.period==1) l("start","开始") else l("date","日期"),12f,header,dim,fs-1)
            mid(if(a.period==1) l("end","结束") else l("start","开始"),w/2,header,dim,fs-1)
        } else {
            text(l("application","应用名称"),12f,header,dim,fs-1)
            if(pct) right("%",barEnd-4,header,dim,fs-1)
            text(l("usage","相对"),barStart,header,dim,fs-1)
        }
        right(l("duration","时长"),timeX,header,dim,fs-1)
        val y0=header+15
        rect(9f,y0-1,w-9,y0,muted)
        val item=if (short) 32f else (fs*2.62f).coerceIn(34f,42f)
        val y1=bottom-6
        clipList(y0,y1,rows*item)
        if(rows==0) mid(if (a.busy) "..." else l("no records","无记录"),w/2,(y0+y1)/2,dim)
        val peak = (data.apps.firstOrNull()?.ms ?: 1L).coerceAtLeast(1L)
        for (i in (scroll/item).toInt() until rows) {
            val cy = y0+(i+.5f)*item-scroll
            if (cy-item/2>=y1) break
            if (detail) {
                val s=data.sessions[i]
                text(if (a.period==1) clock(s.begin,data.zone) else s.begin.day(data.zone).toString().takeLast(5),12f,cy,fg)
                mid(clock(if(a.period==1) s.end else s.begin,data.zone),w/2,cy,dim)
                right(duration(s.ms),timeX,cy,green)
            } else {
                val r=data.apps[i]
                val ratio=r.ms.toFloat()/peak
                text(r.name,12f,cy,fg,fs,cap=barStart-18)
                val units=max(1,((barRight-barStart)/4).toInt())
                for (j in 0 until units) {
                    val frac=j.toFloat()/units
                    val x0=barStart+frac*(barRight-barStart)
                    val col=if (frac >= ratio) muted else gradient(frac)
                    rect(x0,cy-6,x0+(barRight-barStart)/units-1.1f,cy+6,col)
                }
                if(pct) right("%.1f".format(Locale.ROOT,100.0*r.ms/max(1L,data.total)),barEnd-4,cy,dim,fs-1)
                right(duration(r.ms),timeX,cy,if (i==0) green else fg)
                hit(0f,max(y0,cy-item/2),w,min(y1,cy+item/2)) { a.select(r) }
            }
        }
        c.restore()
        footer(true)
    }
    private fun gradient(f:Float):Int {
        val from=if(f<.55f) blue else cyan
        val to=if(f<.55f) cyan else green
        return run {
            val t=if(f<.55f) f/.55f else (f-.55f)/.45f
            Color.rgb((Color.red(from)*(1-t)+Color.red(to)*t).toInt(),(Color.green(from)*(1-t)+Color.green(to)*t).toInt(),(Color.blue(from)*(1-t)+Color.blue(to)*t).toInt())
        }
    }
    private fun clipList(y:Float,end:Float,total:Float) {
        val page=max(1f,end-y)
        limit=max(0f,total-page)
        scroll=scroll.coerceIn(0f,limit)
        if (limit>0) {
            val start=y+scroll/total*page
            rect(w-5,start,w-3,start+page*page/total,cyan)
        }
        c.save(); c.clipRect(4f,y,w-5,end)
    }
    private fun graph(t:Float,b:Float,labels:Boolean=true, offset:Float=0f) {
        val bins=data.bins
        val hourly=bins.size==24
        val peak=max(if(hourly) 3600000L else 1L,bins.maxOrNull() ?: 1L)
        val width=(w-27)/bins.size
        // Cover the entire slot, including the dim cells above a short bar.
        plotBox.set(offset+14f,t,offset+w-13f,if (labels) b+19f else b)
        val steps=max(2,((b-t)/4.3f).toInt())
        val step=(b-t)/steps
        for (i in bins.indices) {
            val x=14+i*width
            val level=(bins[i].toFloat()/peak*steps).roundToInt().coerceAtLeast(if(bins[i]>0) 1 else 0)
            for (j in 0 until steps) {
                val col = when {
                    i==selected -> if (j<level) gold else 0xff473824.toInt()
                    j<level -> gradient(j.toFloat()/steps)
                    j==0 -> muted
                    else -> 0xff141e29.toInt()
                }
                rect(x,b-(j+1)*step,x+width*.79f,b-j*step-1,col)
            }
            if (i==selected) rect(x,b+1,x+width*.79f,b+2.5f,gold)
            if (labels && ((hourly && i%4==0) || (!hourly && (bins.size==7 || i%6==0)))) {
                val tick=if (hourly) i else a.day.minusDays((bins.lastIndex-i).toLong()).dayOfMonth
                mid(tick.toString().padStart(2,'0'),max(21f,x+width*.4f),b+12,dim,fs-2)
            }
        }
        if(labels && hourly) right("24",w-12,b+12,dim,fs-2)
    }

    private val dateBox = RectF()
    private val plotBox = RectF()
    private var selected = -1
    private var dateHeld = false
    private var dragColumn = false
    private var dragging = false
    private val showCalendar = Runnable {
        dateHeld = true
        selected = -1
        month = YearMonth.from(a.day)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }
    fun cancelDatePress() {
        removeCallbacks(showCalendar)
    }

    private fun columnAt(x: Float): Int =
        chartColumn(x - plotBox.left, plotBox.width(), data.bins.size)

    private fun selectColumn(index: Int) {
        if (selected != index) {
            selected = index
            invalidate()
        }
    }

    private var month: YearMonth? = null
    fun closeCalendar(): Boolean {
        cancelDatePress()
        if (month == null) return false
        month = null
        invalidate()
        return true
    }
    private fun calendarGrid(m: YearMonth): CalendarGrid {
        val today = LocalDate.now()
        val first = minOf(data.oldest ?: a.day,today)
        return CalendarGrid(m,first,today)
    }
    private fun calendar(m: YearMonth) {
        val grid = calendarGrid(m)
        val width = min(382f,w-6)
        val row = min(45f,(h-20)/(grid.rows+3f))
        val left = (w-width)/2
        val right = left+width
        val top = (h-row*(grid.rows+3))/2
        val bottom = h-top
        val center = w/2
        val cell = (width-12)/7
        val size = min(fs+1,row*.55f)
        val head = top + row/2
        hits.clear()
        hit(-10f,0f,w+10f,h) { closeCalendar() }
        hit(left,top,right,bottom) {}
        rect(-10f,0f,w+10f,h,0xb8090e16.toInt())
        rect(left,top,right,bottom,bg)
        plain.color=cyan
        plain.style=Paint.Style.STROKE
        plain.strokeWidth=1f
        c.drawRect(left,top,right,bottom,plain)
        plain.style=Paint.Style.FILL
        val title = if (a.zh) m.year.toString()+"年"+m.monthValue+"月" else
            m.format(DateTimeFormatter.ofPattern("MMM yyyy",Locale.ENGLISH))
        mid(title,center,head,fg,size+1)
        val nav = min(46f,(width-104)/4)
        fun arrow(x: Float, label: String, delta: Int) {
            val dest = grid.move(delta)
            mid(label,x+nav/2,head,if(dest==m) muted else green,size+6)
            if (dest!=m) hit(x,top,x+nav,top+row) { month=dest; invalidate() }
        }
        arrow(left,"«",-12)
        arrow(left+nav,"‹",-1)
        arrow(right-2*nav,"›",1)
        arrow(right-nav,"»",12)
        val labels = if(a.zh) listOf("一","二","三","四","五","六","日")
                     else listOf("Mo","Tu","We","Th","Fr","Sa","Su")
        for (i in 0..6)
            mid(labels[i],left+6+(i+.5f)*cell,top+1.5f*row,if(i<5) dim else cyan,size-1)
        rect(left+9,top+row,right-9,top+row+1,muted)
        for (n in 1..m.lengthOfMonth()) {
            val day = m.atDay(n)
            val idx = grid.firstColumn+n-1
            val x = left+6+idx%7*cell
            val y = top+(2+idx/7)*row
            val chosen = day==a.day
            val active = grid.available(day)
            val color = when {
                !active -> 0xff46576a.toInt()
                chosen -> bg
                day==grid.today -> green
                else -> fg
            }
            if (chosen) rect(x+3,y+3,x+cell-3,y+row-3,green)
            mid(n.toString(),x+cell/2,y+row/2,color,size)
            if (active) hit(x,y,x+cell,y+row) {
                closeCalendar()
                a.jump(day)
            }
        }
        rect(left+9,bottom-row-1,right-9,bottom-row,muted)
        mid(l("[today]","[今天]"),(left+center)/2,bottom-row/2,green,size)
        mid(l("[cancel]","[取消]"),(right+center)/2,bottom-row/2,dim,size)
        hit(left,bottom-row,center,bottom) { closeCalendar(); a.jump(grid.today) }
        hit(center,bottom-row,right,bottom) { closeCalendar() }
    }

    private fun footer(files:Boolean) {
        val y=h-23
        text(if (data.updated==0L) "atime" else clock(data.updated,data.zone),3f,y,dim,fs-1)
        if(files) {
            mid(l("[export]","[导出]"),w*.51f,y,cyan)
            hit(w*.33f,h-46,w*.68f,h) { a.openFiles() }
        }
        right(l("[settings]","[设置]"),w-3,y,violet)
        hit(w*.68f,h-46,w,h) { a.go(Page.SETTINGS) }
    }
    private fun menu() {
        val help=a.page==Page.HELP
        val settings=a.page==Page.SETTINGS
        val title=when(a.page) {
            Page.SETTINGS -> l("settings","设置")
            Page.HELP -> l("settings / help","设置 / 帮助")
            else -> l("export","导出")
        }
        text("‹  atime / $title",3f,23f,green,fs+2,bold=true)
        hit(0f,0f,w,48f) { a.back() }
        val last=h-16
        frame(59f,last,if(help) "man atime · Feng-chill" else if(settings) l("config","配置") else l("output","输出"),violet,"v${BuildConfig.VERSION_NAME}")
        if (help) {
            helpPage(last-10)
            return
        }
        val item=52f
        val options=mutableListOf<Triple<String,String,()->Unit>>()
        fun row(label:String,value:String="›",fn:()->Unit) { options.add(Triple(label,value,fn)) }
        if(settings) {
            row(l("language","语言"),l("English","简体中文")) {
                a.zh=!a.zh
                a.prefs.edit().putBoolean("zh",a.zh).apply()
                invalidate()
            }
            row(l("usage access","使用情况访问权限"),if (a.access) l("on","开") else l("off","关")) { a.grant() }
            val auto=a.prefs.contains("auto")
            row(l("daily backup","每日自动备份"),when {
                a.prefs.getBoolean("failed",false) -> l("error","失败")
                auto -> l("on","开")
                else -> l("off","关")
            }) { if (auto) a.stopAuto() else a.file("auto") }
            row(l("backup","完整备份"),"SQLite") { a.file("db") }
            row(l("restore","恢复备份"),"SQLite") { a.file("restore") }
            row(l("help","帮助"),"[?]") { faq = false; expanded = 0; a.go(Page.HELP) }
        } else {
            row(l("from","从"),a.first.toString()) { a.pick(true) }
            row(l("to","至"),a.last.toString()) { a.pick(false) }
            row(l("all dates","全部日期")) {
                a.first=data.oldest ?: LocalDate.now()
                a.last=LocalDate.now()
                invalidate()
            }
            if (a.app!=null) row(l("app","应用"),if(a.one) a.app!!.name else l("all","全部")) {
                a.one=!a.one; invalidate()
            }
            row("CSV","[.csv]") { a.file("csv") }
            row("JSONL","[.jsonl]") { a.file("jsonl") }
            row(l("full backup","完整备份"),"[.db]") { a.file("db") }
        }
        clipList(72f,last-8,options.size*item)
        options.forEachIndexed { i,(label,value,fn) ->
            val y=72f+i*item-scroll
            text(label,15f,y+item/2,fg,fs+1)
            text(value,w-15,y+item/2,cyan,fs,Paint.Align.RIGHT,cap=w*.46f)
            if(i+1<options.size) rect(15f,y+item-1,w-15,y+item,muted)
            hit(0f,max(y,72f),w,min(last-8,y+item),fn)
        }
        c.restore()
    }
    private var faq = false
    private var expanded = 0
    private data class HelpKey(val zh: Boolean, val faq: Boolean, val width: Int, val font: Float)
    private data class Section(val heading: StaticLayout, val body: StaticLayout)
    private var helpKey: HelpKey? = null
    private var sections = emptyList<Section>()

    // Use Android line breaking for Chinese punctuation and English word boundaries.
    // Keep the current tab laid out while scrolling.
    private fun layoutHelp() {
        val key = HelpKey(a.zh, faq, w.toInt(), fs)
        if (helpKey == key) return
        val locale = if (a.zh) Locale.SIMPLIFIED_CHINESE else Locale.ENGLISH
        val config = android.content.res.Configuration(resources.configuration)
        config.setLocale(locale)
        val res = a.createConfigurationContext(config).resources
        val entries = res.getStringArray(if (faq) R.array.faq else R.array.help)
        fun layout(s: String, heading: Boolean): StaticLayout {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.MONOSPACE
                textLocale = locale
                textSize = fs + 1
                isFakeBoldText = heading
                color = if (heading) green else fg
            }
            val inset = if (faq && heading) 69 else 32
            return StaticLayout.Builder.obtain(s, 0, s.length, paint, key.width-inset)
                .setIncludePad(false).setLineSpacing(0f, 1.18f).build()
        }
        sections = entries.toList().chunked(2).map { (title, body) ->
            Section(layout(title, true), layout(body, false))
        }
        helpKey = key
    }

    private fun helpPage(last: Float) {
        layoutHelp()
        val y0 = 118f
        val half = w/2
        for (tab in 0..1) {
            val selected = faq == (tab == 1)
            val title = if (tab == 1) l("Q&A","常见问题") else l("guide","使用指南")
            mid(if (selected) "[$title]" else title, (tab+.5f)*half, 92f, if (selected) cyan else dim)
            hit(tab*half, 69f, (tab+1)*half, y0) {
                if (!selected) { faq = tab == 1; reset() }
            }
        }
        rect(11f,y0-1,w-11,y0,muted)
        fun headerHeight(s: Section) = max(46f, s.heading.height + 20f)
        fun height(i: Int, s: Section) = headerHeight(s) +
            if (!faq || expanded == i) s.body.height + 16f else 0f
        var total = 0f
        sections.forEachIndexed { i,s -> total += height(i,s) }
        clipList(y0,last,total)
        fun draw(layout: StaticLayout, x: Float, y: Float) {
            c.save()
            c.translate(x,y)
            layout.draw(c)
            c.restore()
        }
        var y = y0-scroll
        sections.forEachIndexed { i, s ->
            val end = y + height(i,s)
            if (end > y0 && y < last) {
                val head = headerHeight(s)
                val open = !faq || expanded == i
                val textY = y + (head-s.heading.height)/2
                draw(s.heading, if (faq) 42f else 16f, textY)
                if (faq) {
                    val lineY = textY + s.heading.getLineBaseline(0) - fs*.35f
                    text((i+1).toString().padStart(2,'0'), 13f, lineY, dim, fs-1)
                    right(if (open) "−" else "+", w-12, lineY, cyan, fs+2)
                    val top = y
                    hit(0f,max(y0,top),w,min(last,top+head)) {
                        // Keep the chosen question visible when the previous one closes.
                        var offset = 0f
                        for (j in 0 until i) offset += headerHeight(sections[j])
                        expanded = if (open) -1 else i
                        val needed = min(last-y0, height(i,s))
                        val target = top.coerceIn(y0, max(y0,last-needed))
                        scroll = max(0f, offset-(target-y0))
                        invalidate()
                    }
                }
                if (open) draw(s.body,16f,y+head)
                if (i < sections.lastIndex) rect(13f,end-1,w-13,end,muted)
            }
            y = end
        }
        c.restore()
    }

    private var x0=0f
    private var y0=0f
    private var origin=0f
    override fun onTouchEvent(e:MotionEvent):Boolean {
        val d=minOf(density,(width-leftPad-rightPad)/306f)
        val x=(e.x-leftPad)/d-((width-leftPad-rightPad)/d-w)/2
        val y=(e.y-top)/d
        when(e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0=x; y0=y; origin=scroll
                dateHeld=false
                dragging=false
                dragColumn=month==null && selected>=0 && plotBox.contains(x,y) && columnAt(x)==selected
                if (month==null && dateBox.contains(x,y))
                    postDelayed(showCalendar,ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                cancelDatePress()
                dateHeld=true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dateHeld) return true
                val dx=abs(x-x0)
                val dy=abs(y-y0)
                if (max(dx,dy)>=10 || !dateBox.contains(x,y)) cancelDatePress()
                if (dragColumn && (dragging || dx>5 && dx>dy)) {
                    dragging=true
                    selectColumn(columnAt(x))
                } else if (month==null && dy>8 && dy>dx) {
                    scroll=(origin+y0-y).coerceIn(0f,limit)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                cancelDatePress()
                // Releasing a long press must not also pick a date under the finger.
                if (dateHeld || dragging) return true
                if(abs(x-x0)>60 && abs(x-x0)>abs(y-y0) && (a.page==Page.HOME || a.page==Page.APP)) {
                    val delta = if(x>x0) -1 else 1
                    val m = month
                    if (m==null) a.shift(delta) else { month=calendarGrid(m).move(delta); invalidate() }
                } else if(abs(x-x0)<10 && abs(y-y0)<10) {
                    performClick()
                    if (month==null && plotBox.contains(x,y) && plotBox.contains(x0,y0)) {
                        val index = columnAt(x)
                        selectColumn(if (index==selected) -1 else index)
                    } else {
                        selectColumn(-1)
                        hits.lastOrNull { it.first.contains(x,y) }?.second?.invoke()
                    }
                }
            }
        }
        return true
    }
    override fun performClick():Boolean { super.performClick(); return true }
}

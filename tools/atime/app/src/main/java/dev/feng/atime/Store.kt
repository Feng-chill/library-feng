// Copyright (c) 2026 Feng-chill
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.feng.atime

import android.app.AppOpsManager
import android.app.job.*
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.*
import android.database.sqlite.*
import android.os.Process
import android.os.UserManager
import java.time.*
import java.util.UUID
import java.util.concurrent.Executors

val worker = Executors.newSingleThreadExecutor()
@Suppress("DEPRECATION")
fun Context.allowed() = getSystemService(AppOpsManager::class.java)
    .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED
fun Context.schedule() {
    val jobs = getSystemService(JobScheduler::class.java)
    if (jobs.getPendingJob(106) == null)
        jobs.schedule(JobInfo.Builder(106,ComponentName(this,Collector::class.java))
            .setPeriodic(6*3600_000L).setPersisted(true).build())
}
class Collector : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        worker.execute {
            val failed = runCatching {
                if (allowed()) Store(this).use { it.collect(); it.autoBackup() }
            }.isFailure
            jobFinished(params,failed)
        }
        return true
    }
    override fun onStopJob(params: JobParameters) = true
}

data class Row(val pkg: String, val name: String, val ms: Long, val count: Int)
data class Stats(val total: Long = 0, val bins: LongArray = LongArray(24),
                 val apps: List<Row> = emptyList(), val sessions: List<Span> = emptyList(),
                 val days: Int = 0, val partial: Boolean = false, val updated: Long = 0,
                 val oldest: LocalDate? = null, val zone: ZoneId = ZoneId.systemDefault(),
                 val recorded: BooleanArray = BooleanArray(bins.size))
const val DB = "atime.db"
const val ALGORITHM = 3
class Store(val ctx: Context) : SQLiteOpenHelper(ctx, DB, null, 1) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.rawQuery("PRAGMA journal_mode=DELETE",null).use { it.moveToFirst() }
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE meta(source TEXT PRIMARY KEY,through INTEGER)")
        db.execSQL("INSERT INTO meta VALUES(?,0)",arrayOf(UUID.randomUUID().toString()))
        db.execSQL("CREATE TABLE apps(pkg TEXT PRIMARY KEY,label TEXT NOT NULL)")
        db.execSQL("CREATE TABLE events(t INTEGER,kind INTEGER,pkg TEXT,cls TEXT,UNIQUE(t,kind,pkg,cls))")
        db.execSQL("CREATE TABLE days(day TEXT PRIMARY KEY,zone TEXT,screen INTEGER,partial INTEGER,updated INTEGER,algorithm INTEGER)")
        db.execSQL("CREATE TABLE sessions(day TEXT,pkg TEXT,b INTEGER,e INTEGER,PRIMARY KEY(day,pkg,b)) WITHOUT ROWID")
        db.execSQL("CREATE TABLE daily(day TEXT,pkg TEXT,ms INTEGER,fg INTEGER,n INTEGER,PRIMARY KEY(day,pkg)) WITHOUT ROWID")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unknown schema")
    private fun name(pkg: String): String = runCatching {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)).toString()
    }.getOrDefault(pkg.substringAfterLast('.'))

    fun collect() {
        if (!ctx.allowed() || !ctx.getSystemService(UserManager::class.java).isUserUnlocked) return
        val db = writableDatabase
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = now.day(zone)
        val last = db.compileStatement("SELECT through FROM meta").use { it.simpleQueryForLong() }
        val lo = maxOf(today.minusDays(9).start(zone),last - 900_000)
        val manager = ctx.getSystemService(UsageStatsManager::class.java)
        val record = UsageEvents.Event()
        val pending = linkedSetOf<String>()
        db.beginTransaction()
        try {
            db.compileStatement("INSERT OR IGNORE INTO events VALUES(?,?,?,?)").use { insert ->
                var start = lo
                while (start < now) {
                    val end = minOf(now,start + 86400_000L)
                    val data = manager.queryEvents(start,end) ?: error("Usage unavailable")
                    while (data.hasNextEvent() && data.getNextEvent(record)) {
                        val type = record.eventType
                        if (type !in types) continue
                        val hasApp = type == RESUME || type == PAUSE || type == STOP
                        val pkg = if (hasApp) record.packageName ?: continue else ""
                        if (hasApp) pending.add(pkg)
                        insert.bindLong(1, record.timeStamp)
                        insert.bindLong(2,type.toLong())
                        insert.bindString(3,pkg)
                        insert.bindString(4,if (hasApp) record.className.orEmpty() else "")
                        insert.executeInsert()
                    }
                    start = end
                }
            }
            if (!ctx.allowed()) return
            val earliest = db.rawQuery("SELECT min(t) FROM events WHERE t>=?",arrayOf(lo.toString())).use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else if (last > 0 && now-last < 36*3600_000L) last else return
            }
            for (pkg in pending) db.execSQL("INSERT OR REPLACE INTO apps VALUES(?,?)",arrayOf(pkg,name(pkg)))
            var day = if (last == 0L) earliest.day(zone) else minOf(lo.day(zone),today)
            val gap = last != 0L && earliest - last > 36*3600_000L
            if (last > 0 && last < lo && last.day(zone) < day) {
                rebuild(db,last.day(zone),zone,last,true)
            }
            while (day <= today) {
                val clipped = (last == 0L || gap) && day <= earliest.day(zone)
                if (!clipped || day >= earliest.day(zone) || last > 0 && day <= last.day(zone))
                    rebuild(db,day,zone,now,clipped)
                day = day.plusDays(1)
            }
            val stale = ArrayList<Pair<LocalDate,Long>>()
            db.rawQuery("SELECT day,updated FROM days WHERE algorithm<? ORDER BY day",arrayOf(ALGORITHM.toString())).use { c ->
                while (c.moveToNext()) stale.add(LocalDate.parse(c.getString(0)) to c.getLong(1))
            }
            for ((date, through) in stale) rebuild(db,date,zone,through,through < date.plusDays(1).start(zone))
            db.execSQL("UPDATE meta SET through=?",arrayOf(now))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun rebuild(db: SQLiteDatabase, date: LocalDate, local: ZoneId, now: Long, clipped: Boolean) {
        val key = date.toString()
        var zone = local
        var partial = clipped
        db.rawQuery("SELECT zone,partial FROM days WHERE day=?",arrayOf(key)).use {
            if (it.moveToFirst()) {
                zone = ZoneId.of(it.getString(0))
                partial = partial || it.getInt(1) != 0
            }
        }
        val start = date.start(zone)
        val end = minOf(date.plusDays(1).start(zone),now)
        if (end <= start) return
        // A partial snapshot restored from another day may end mid-session.
        // Carry across midnight only when we have coverage up to that boundary.
        val prev = date.minusDays(1)
        val scanFrom = db.rawQuery("SELECT updated FROM days WHERE day=?",arrayOf(prev.toString())).use {
            if (it.moveToFirst() && it.getLong(0) >= start) prev.start(zone) else start
        }
        val query = "SELECT t,kind,pkg,cls FROM events WHERE t>=? AND t<? ORDER BY t,rowid"
        val timeline = db.rawQuery(query,arrayOf(scanFrom.toString(),end.toString())).use { c ->
            reduce(sequence {
                while (c.moveToNext()) yield(Event(c.getLong(0),c.getInt(1),c.getString(2),c.getString(3)))
            },start,end)
        }
        db.execSQL("DELETE FROM sessions WHERE day=?",arrayOf(key))
        db.execSQL("DELETE FROM daily WHERE day=?",arrayOf(key))
        db.execSQL("INSERT OR REPLACE INTO days VALUES(?,?,?,?,?,?)",
            arrayOf<Any>(key,zone.id,timeline.device.sumOf { it.ms },if(partial) 1 else 0,now,ALGORITHM))
        db.compileStatement("INSERT INTO sessions VALUES(?,?,?,?)").use { st ->
            fun add(pkg: String, spans: List<Span>) {
                for (s in spans) {
                    st.bindString(1,key); st.bindString(2,pkg); st.bindLong(3,s.begin); st.bindLong(4,s.end)
                    st.executeInsert()
                }
            }
            add("",timeline.device)
            for (pkg in timeline.foreground.keys + timeline.visible.keys) {
                val spans = timeline.visible[pkg].orEmpty()
                add(pkg,spans)
                db.execSQL("INSERT INTO daily VALUES(?,?,?,?,?)",arrayOf<Any>(key,pkg,spans.sumOf { it.ms },
                    timeline.foreground[pkg].orEmpty().sumOf { it.ms },spans.size))
            }
        }
    }

    fun read(end: LocalDate, length: Int, app: String?): Stats {
        val db = readableDatabase
        val start = end.minusDays(length-1L)
        val range = arrayOf(start.toString(),end.toString())
        val oldest = db.rawQuery("SELECT min(day) FROM days",null).use {
            it.moveToFirst(); it.getString(0)?.let(LocalDate::parse)
        }
        var n = 0
        var updated = 0L
        var partial = false
        var total = 0L
        var zone = ZoneId.systemDefault()
        val bins = LongArray(if (length == 1) 24 else length)
        val recorded = BooleanArray(bins.size)
        db.rawQuery("SELECT day,screen,partial,updated,zone FROM days WHERE day BETWEEN ? AND ? ORDER BY day",range).use { c ->
            while (c.moveToNext()) {
                n++
                total += c.getLong(1)
                if (length > 1) {
                    val index = (LocalDate.parse(c.getString(0)).toEpochDay()-start.toEpochDay()).toInt()
                    recorded[index] = true
                    bins[index] = c.getLong(1)
                }
                partial = partial || c.getInt(2) == 1
                updated = c.getLong(3)
                zone = ZoneId.of(c.getString(4))
            }
        }
        val rows = ArrayList<Row>()
        db.rawQuery("""SELECT pkg,label,sum(ms),sum(n) FROM daily JOIN apps USING(pkg)
            WHERE day BETWEEN ? AND ? AND ms>0 GROUP BY pkg ORDER BY sum(ms) DESC,pkg""",range).use { c ->
            while (c.moveToNext()) rows.add(Row(c.getString(0),c.getString(1),c.getLong(2),c.getInt(3)))
        }
        val spans = ArrayList<Span>()
        if (app != null) {
            bins.fill(0)
            total = rows.find { it.pkg == app }?.ms ?: 0L
        }
        if (length == 1 || app != null) {
            db.rawQuery("SELECT b,e,day FROM sessions WHERE day BETWEEN ? AND ? AND pkg=? ORDER BY day DESC,b DESC",
                range + (app ?: "")).use { c ->
                while (c.moveToNext()) {
                    val s = Span(c.getLong(0),c.getLong(1))
                    if (app != null) spans.add(s)
                    if (length == 1) {
                        var t = s.begin
                        while (t < s.end) {
                            val z = Instant.ofEpochMilli(t).atZone(zone)
                            val next = minOf(s.end,z.withMinute(0).withSecond(0).withNano(0).plusHours(1).toInstant().toEpochMilli())
                            bins[z.hour] += next - t
                            t = next
                        }
                    } else bins[(LocalDate.parse(c.getString(2)).toEpochDay()-start.toEpochDay()).toInt()] += s.ms
                }
            }
        }
        if (length == 1 && n > 0) {
            // Distinguish hours that have not started from measured zero use.
            for (hour in bins.indices) {
                val startMs = end.atTime(hour,0).atZone(zone).toInstant().toEpochMilli()
                recorded[hour] = startMs < updated || bins[hour] > 0
            }
        }
        return Stats(total,bins,rows,spans,n,partial || n < length,updated,oldest,zone,recorded)
    }
}

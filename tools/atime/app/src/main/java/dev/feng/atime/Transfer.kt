// Copyright (c) 2026 Feng-chill
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.feng.atime

import android.content.*
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

data class Export(val format: String, val first: String, val last: String, val pkg: String?)
private fun csv(value: String): String {
    // Avoid opening arbitrary application labels as spreadsheet formulas.
    val safe = if (value.trimStart().firstOrNull() in listOf('=', '+', '-', '@')) "'$value" else value
    return "\"" + safe.replace("\"","\"\"") + "\""
}
fun Store.export(uri: Uri, request: Export) {
    val resolver = ctx.contentResolver
    if (request.format == "db") {
        snapshot(ctx,uri)
        return
    }
    val db = readableDatabase
    val id = db.compileStatement("SELECT source FROM meta").use { it.simpleQueryForString() }
    val keys = mutableListOf(request.first,request.last)
    val extra = request.pkg?.let { keys.add(it); " AND d.pkg=?" } ?: ""
    val sql = """SELECT day,d.pkg,label,ms,fg,n,zone,screen,partial,updated,algorithm
        FROM daily d JOIN days USING(day) JOIN apps USING(pkg)
        WHERE day BETWEEN ? AND ? $extra ORDER BY day,ms DESC,d.pkg"""
    val json = request.format=="jsonl"
    resolver.openOutputStream(uri,"wt")!!.bufferedWriter(Charsets.UTF_8).use { out ->
        if (!json) out.write("date,package,app,screen_seconds,screen_time,screen_ms,foreground_ms,sessions,timezone,device_screen_ms,status,updated_at_ms,algorithm,source_id\r\n")
        db.rawQuery(sql,keys.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                val date=c.getString(0)
                val pkg=c.getString(1)
                val label=c.getString(2)
                val ms=c.getLong(3)
                val fg=c.getLong(4)
                val count=c.getInt(5)
                val zone=c.getString(6)
                val screen=c.getLong(7)
                val updated=c.getLong(9)
                val version=c.getInt(10)
                val status=when {
                    c.getInt(8)!=0 -> "partial"
                    updated < LocalDate.parse(date).plusDays(1).start(java.time.ZoneId.of(zone)) -> "open"
                    else -> "complete"
                }
                if (json) {
                    out.write(JSONObject().put("schema_version",1).put("source","atime")
                        .put("device_id",id).put("type","app_usage_daily").put("date",date)
                        .put("package",pkg).put("label",label).put("timezone",zone)
                        .put("screen_ms",ms).put("foreground_ms",fg).put("sessions",count)
                        .put("device_screen_ms",screen).put("status",status).put("complete",status=="complete")
                        .put("updated_at_ms",updated).put("algorithm_version",version).toString())
                    out.write("\n")
                } else {
                    out.write(listOf(date,csv(pkg),csv(label),(ms/1000).toString(),duration(ms),ms,fg,
                        count,csv(zone),screen,status,updated,version,csv(id)).joinToString(","))
                    out.write("\r\n")
                }
            }
        }
    }
}

// Database access is serialised on worker. Copy a closed rollback-journal database.
fun Store.snapshot(context: Context, uri: Uri) {
    writableDatabase
    close()
    val source = context.getDatabasePath(DB)
    check(source.length()>0 && !File(source.path+"-wal").exists())
    context.contentResolver.openOutputStream(uri,"wt")!!.use { out ->
        source.inputStream().use { it.copyTo(out) }
    }
}
fun Store.autoBackup() {
    val prefs=ctx.getSharedPreferences("options",Context.MODE_PRIVATE)
    val uri=prefs.getString("auto",null) ?: return
    val date=LocalDate.now().toString()
    if (date==prefs.getString("saved",null)) return
    runCatching { snapshot(ctx,Uri.parse(uri)) }
        .onSuccess { prefs.edit().putString("saved",date).remove("failed").apply() }
        .onFailure { prefs.edit().putBoolean("failed",true).apply() }
}

// Only import data from known tables. Never replace an installed database with external SQL.
// A restore fills missing dates atomically. Local days always win on collisions.
fun Store.restore(uri: Uri): Int {
    val tmp=File.createTempFile("atime-", ".db",ctx.cacheDir)
    try {
        ctx.contentResolver.openInputStream(uri)!!.use { input ->
            tmp.outputStream().use { input.copyTo(it) }
        }
        val db=writableDatabase
        val tables=mapOf("apps" to "pkg,label", "days" to "day,zone,screen,partial,updated,algorithm",
            "daily" to "day,pkg,ms,fg,n", "sessions" to "day,pkg,b,e", "events" to "t,kind,pkg,cls")
        SQLiteDatabase.openDatabase(tmp.path,null,SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { old ->
            check(old.version==1 && old.isDatabaseIntegrityOk)
            for (table in tables.keys+"meta") {
                old.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name=?",arrayOf(table)).use {
                    require(it.moveToFirst() && it.getString(0).startsWith("CREATE TABLE ",true))
                }
            }
            val source=old.compileStatement("SELECT source FROM meta").use { it.simpleQueryForString() }
            java.util.UUID.fromString(source)
            val ranges=mutableListOf<Pair<Long,Long>>()
            val missing=mutableSetOf<String>()
            db.beginTransaction()
            try {
                val has=db.compileStatement("SELECT count(*) FROM days WHERE day=?")
                has.use {
                    old.rawQuery("SELECT day,zone FROM days ORDER BY day",null).use { days ->
                        while(days.moveToNext()) {
                            val key=days.getString(0)
                            val day=LocalDate.parse(key)
                            val zone=java.time.ZoneId.of(days.getString(1))
                            has.bindString(1,key)
                            if (has.simpleQueryForLong()==0L) {
                                missing.add(key)
                                ranges.add(day.start(zone) to day.plusDays(1).start(zone))
                            }
                        }
                    }
                }
                if (missing.isEmpty()) return 0
                val existing=db.compileStatement("SELECT count(*) FROM days").use { it.simpleQueryForLong() }
                if (existing==0L) db.execSQL("UPDATE meta SET source=?",arrayOf(source))
                for ((table,cols) in tables) {
                    val qs=cols.split(',').joinToString(",") { "?" }
                    val order=if(table=="events") " ORDER BY t,rowid" else ""
                    db.compileStatement("INSERT OR IGNORE INTO $table($cols) VALUES($qs)").use { insert ->
                        old.rawQuery("SELECT $cols FROM $table$order",null).use { c ->
                            var i=0
                            while(c.moveToNext()) {
                                if(table=="events") {
                                    val t=c.getLong(0)
                                    while(i<ranges.size && t>=ranges[i].second) i++
                                    if (i>=ranges.size || t<ranges[i].first) continue
                                } else if (table!="apps" && c.getString(0) !in missing) continue
                                for (j in 0 until c.columnCount) {
                                    check(!c.isNull(j))
                                    if(c.getType(j)==android.database.Cursor.FIELD_TYPE_INTEGER) insert.bindLong(j+1,c.getLong(j))
                                    else insert.bindString(j+1,c.getString(j))
                                }
                                insert.executeInsert()
                            }
                        }
                    }
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            return missing.size
        }
    } finally { SQLiteDatabase.deleteDatabase(tmp) }
}

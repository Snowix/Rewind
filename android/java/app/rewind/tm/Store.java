package app.rewind.tm;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Local-only store. events+inputs keep the frame-by-frame replay; the other
 * four tables back the clipboard, snippet, vault and notification workspaces.
 * All queries bind user values; nothing is concatenated from user input.
 */
public final class Store extends SQLiteOpenHelper {
    private static final String TAG = "RewindStore";
    private static final String DB = "rewind.db";
    private static final int VER = 14;
    private static final int MAX_ROWS = 20000;

    public static final int SOURCE_CAPTURE = 0;
    public static final int SOURCE_SIMULATED = 1;
    public static final int SOURCE_IMPORTED = 2;

    private static Store sInstance;
    private final Context appCtx;

    private Store(Context c) {
        super(c.getApplicationContext(), DB, null, VER);
        appCtx = c.getApplicationContext();
    }

    public static synchronized Store get(Context c) {
        if (sInstance == null) sInstance = new Store(c);
        return sInstance;
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        createAll(db);
        createSyncTriggers(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        createAll(db);
        /* 增量同步的三件基础设施。ALTER 必须在建触发器之前，
           否则触发器引用的 uid / rev / ck 列还不存在。 */
        if (oldV < 14) {
            for (String col : new String[]{
                    "kind TEXT DEFAULT 'text'", "name TEXT DEFAULT ''", "size INTEGER DEFAULT 0",
                    "mime TEXT DEFAULT ''", "thumb TEXT DEFAULT ''", "path TEXT DEFAULT ''",
                    "remote TEXT DEFAULT ''"}) {
                try { db.execSQL("ALTER TABLE clips ADD COLUMN " + col); }
                catch (Exception ignored) { }
            }
        }
        if (oldV < 13) {
            for (String t : new String[]{"events", "clips", "snippets", "vault",
                    "notifications", "bookmarks"}) {
                try { db.execSQL("ALTER TABLE " + t + " ADD COLUMN uid TEXT DEFAULT ''"); }
                catch (Exception ignored) { }
                try { db.execSQL("ALTER TABLE " + t + " ADD COLUMN rev INTEGER DEFAULT 0"); }
                catch (Exception ignored) { }
                try { db.execSQL("ALTER TABLE " + t + " ADD COLUMN ck TEXT DEFAULT ''"); }
                catch (Exception ignored) { }
            }
            backfillSyncColumns(db);
            createSyncTriggers(db);
        }
        if (oldV < 3) {
            try { db.execSQL("ALTER TABLE vault ADD COLUMN extra TEXT DEFAULT ''"); }
            catch (Exception ignored) { } // 列已存在
        }
        if (oldV < 4) {
            for (String t : new String[]{"events", "clips", "snippets", "vault", "notifications"}) {
                try { db.execSQL("ALTER TABLE " + t + " ADD COLUMN src TEXT DEFAULT ''"); }
                catch (Exception ignored) { }
            }
            try { db.execSQL("ALTER TABLE snippets ADD COLUMN tags TEXT DEFAULT '[]'"); }
            catch (Exception ignored) { }
        }
        if (oldV < 5) {
            /* 密码本可选用应用图标；兼容导入格式也复用这一列。 */
            try { db.execSQL("ALTER TABLE vault ADD COLUMN icon TEXT DEFAULT ''"); }
            catch (Exception ignored) { }
        }
        if (oldV < 6) {
            /* 密码本新增独立的「应用」字段，与名称分开存，便于通知栏/无障碍按应用名匹配。 */
            try { db.execSQL("ALTER TABLE vault ADD COLUMN app TEXT DEFAULT ''"); }
            catch (Exception ignored) { }
        }
        /* 书签簿（新表由 createAll 建好，无需 ALTER） */
        if (oldV < 8) {
            /* 书签新增「已读 / favicon」，并加一张 folders 表存空文件夹。
               createAll 已经建过新列（IF NOT EXISTS 不会补列），所以这里必须 ALTER。 */
            try { db.execSQL("ALTER TABLE bookmarks ADD COLUMN is_read INTEGER DEFAULT 0"); }
            catch (Exception ignored) { }
            try { db.execSQL("ALTER TABLE bookmarks ADD COLUMN favicon TEXT DEFAULT ''"); }
            catch (Exception ignored) { }
            try { db.execSQL("ALTER TABLE bookmarks ADD COLUMN created_at INTEGER DEFAULT 0"); }
            catch (Exception ignored) { }
        }
        /* 离线快照（.mht 的本地路径） */
        if (oldV < 9) {
            try { db.execSQL("ALTER TABLE bookmarks ADD COLUMN snapshot TEXT DEFAULT ''"); }
            catch (Exception ignored) { }
        }
        /* 关联应用额外存一份包名 —— 从应用列表选的按包名精确匹配，手填的按名称匹配 */
        if (oldV < 11) {
            try { db.execSQL("ALTER TABLE vault ADD COLUMN apppkg TEXT DEFAULT ''"); }
            catch (Exception ignored) { }
        }
        /* 剪切板支持分组，筛选与「更多 → 分组」共用这一列 */
        if (oldV < 12) {
            try { db.execSQL("ALTER TABLE clips ADD COLUMN grp TEXT DEFAULT ''"); }
            catch (Exception ignored) { }
        }
        /* 密码本条目标记「浏览器」，并单独存一个网址用于浏览器页面匹配 */
        if (oldV < 10) {
            try { db.execSQL("ALTER TABLE vault ADD COLUMN browser INTEGER DEFAULT 0"); }
            catch (Exception ignored) { }
            try { db.execSQL("ALTER TABLE vault ADD COLUMN url TEXT DEFAULT ''"); }
            catch (Exception ignored) { }
        }
    }

    private static void createAll(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS events ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT, package TEXT NOT NULL, app_name TEXT,"
                + "timestamp INTEGER NOT NULL, text TEXT NOT NULL, duration INTEGER DEFAULT 0,"
                + "starred INTEGER DEFAULT 0, tags TEXT DEFAULT '', note TEXT DEFAULT '',"
                + "source INTEGER DEFAULT 0, src TEXT DEFAULT '',"
                + "uid TEXT DEFAULT '', rev INTEGER DEFAULT 0, ck TEXT DEFAULT '')");
        db.execSQL("CREATE TABLE IF NOT EXISTS inputs ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT, event_id INTEGER NOT NULL,"
                + "sequence INTEGER NOT NULL, timestamp INTEGER NOT NULL, text TEXT NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_inputs_event ON inputs(event_id, sequence)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_events_ts ON events(timestamp DESC)");
        db.execSQL("CREATE TABLE IF NOT EXISTS clips ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL,"
                + "timestamp INTEGER NOT NULL, pinned INTEGER DEFAULT 0, src TEXT DEFAULT '',"
                + "grp TEXT DEFAULT '', uid TEXT DEFAULT '', rev INTEGER DEFAULT 0, ck TEXT DEFAULT '',"
                + "kind TEXT DEFAULT 'text', name TEXT DEFAULT '', size INTEGER DEFAULT 0,"
                + "mime TEXT DEFAULT '', thumb TEXT DEFAULT '', path TEXT DEFAULT '',"
                + " remote TEXT DEFAULT '')");
        db.execSQL("CREATE TABLE IF NOT EXISTS snippets ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, grp TEXT DEFAULT '',"
                + "timestamp INTEGER NOT NULL, sort_order INTEGER DEFAULT 0, "
                + "src TEXT DEFAULT '', tags TEXT DEFAULT '[]',"
                + " uid TEXT DEFAULT '', rev INTEGER DEFAULT 0, ck TEXT DEFAULT '')");
        db.execSQL("CREATE TABLE IF NOT EXISTS vault ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, account TEXT DEFAULT '',"
                + "secret TEXT NOT NULL, note TEXT DEFAULT '', tags TEXT DEFAULT '',"
                + "extra TEXT DEFAULT '', favorite INTEGER DEFAULT 0, timestamp INTEGER NOT NULL, "
                + "src TEXT DEFAULT '', icon TEXT DEFAULT '', app TEXT DEFAULT '',"
                + "browser INTEGER DEFAULT 0, url TEXT DEFAULT '', apppkg TEXT DEFAULT '',"
                + " uid TEXT DEFAULT '', rev INTEGER DEFAULT 0, ck TEXT DEFAULT '')");
        db.execSQL("CREATE TABLE IF NOT EXISTS notifications ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT, package TEXT DEFAULT '',"
                + "title TEXT DEFAULT '', text TEXT DEFAULT '', category TEXT DEFAULT 'other',"
                + "timestamp INTEGER NOT NULL, is_read INTEGER DEFAULT 0, src TEXT DEFAULT '',"
                + " uid TEXT DEFAULT '', rev INTEGER DEFAULT 0, ck TEXT DEFAULT '')");
        /* 工作区「书签簿」——title/url/folder/tags/summary，folder 用 "a/b" 表示层级 */
        db.execSQL("CREATE TABLE IF NOT EXISTS bookmarks ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, url TEXT NOT NULL,"
                + "folder TEXT DEFAULT '', tags TEXT DEFAULT '[]', summary TEXT DEFAULT '',"
                + "timestamp INTEGER NOT NULL, sort_order INTEGER DEFAULT 0, src TEXT DEFAULT '',"
                + "is_read INTEGER DEFAULT 0, favicon TEXT DEFAULT '', created_at INTEGER DEFAULT 0,"
                + "snapshot TEXT DEFAULT '', uid TEXT DEFAULT '', rev INTEGER DEFAULT 0,"
                + " ck TEXT DEFAULT '')");
        /* 文件夹单独存一份，空文件夹才不会因为「没有书签」而消失 */
        db.execSQL("CREATE TABLE IF NOT EXISTS folders ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT, path TEXT UNIQUE NOT NULL,"
                + "created_at INTEGER DEFAULT 0)");
        /* 增量同步。rev_seq 是单设备单调递增的版本号发生器，
           tombstones 记录「某一行被删除」，否则删除永远传不到对端。 */
        db.execSQL("CREATE TABLE IF NOT EXISTS rev_seq (id INTEGER PRIMARY KEY, v INTEGER NOT NULL)");
        db.execSQL("INSERT OR IGNORE INTO rev_seq(id,v) VALUES(1,0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS tombstones ("
                + "tbl TEXT NOT NULL, uid TEXT DEFAULT '', ck TEXT DEFAULT '',"
                + "rev INTEGER NOT NULL, ts INTEGER DEFAULT 0)");
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_tomb_key ON tombstones(tbl, ck)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tomb_rev ON tombstones(rev)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_notify_ts ON notifications(timestamp DESC)");
    }

    /* ------------------------------------------------  增量同步基础件 */

    /** 每张同步表的「内容指纹」表达式。触发器用 NEW./OLD. 前缀，回填用裸列名。
     *  两端用同一条表达式算出同一个字符串，接收端才能把「同一行」认出来。 */
    private static final String[][] CK_SQL = {
            {"events", "IFNULL(%s.text,'')||char(31)||IFNULL(%s.package,'')||char(31)||%s.timestamp"},
            {"clips", "IFNULL(%s.text,'')"},
            {"snippets", "IFNULL(%s.text,'')"},
            {"vault", "IFNULL(%s.name,'')||char(31)||IFNULL(%s.account,'')"},
            {"notifications", "IFNULL(%s.package,'')||char(31)||IFNULL(%s.title,'')||char(31)"
                    + "||IFNULL(%s.text,'')||char(31)||%s.timestamp"},
            {"bookmarks", "IFNULL(%s.url,'')"},
    };

    /** 每条 INSERT 自动补 uid + rev + ck；每条 UPDATE 自动升 rev 并刷新 ck；
     *  每条 DELETE 自动写墓碑。放在数据库层是因为增删改入口有几十个，
     *  任何一处漏写都会让「编辑 / 删除」静默不同步。 */
    private static void createSyncTriggers(SQLiteDatabase db) {
        db.execSQL("INSERT OR IGNORE INTO rev_seq(id,v) VALUES(1,0)");
        for (String[] row : CK_SQL) {
            String t = row[0];
            String ckNew = String.format(row[1], "NEW", "NEW", "NEW", "NEW", "NEW");
            String ckOld = String.format(row[1], "OLD", "OLD", "OLD", "OLD", "OLD");
            db.execSQL("CREATE TRIGGER IF NOT EXISTS trg_" + t + "_ins AFTER INSERT ON " + t
                    + " WHEN IFNULL(NEW.uid,'')='' OR IFNULL(NEW.rev,0)=0 BEGIN"
                    + " UPDATE rev_seq SET v=v+1 WHERE id=1;"
                    + " UPDATE " + t + " SET"
                    + " uid=CASE WHEN IFNULL(NEW.uid,'')='' THEN lower(hex(randomblob(10)))"
                    + "      ELSE NEW.uid END,"
                    + " rev=CASE WHEN IFNULL(NEW.rev,0)=0 THEN (SELECT v FROM rev_seq WHERE id=1)"
                    + "      ELSE NEW.rev END,"
                    + " ck=" + ckNew + " WHERE _id=NEW._id; END");
            /* uid 变了说明是「认领对端身份」，不该算内容变更；rev 变了说明是同步写入，
               也不该再升版本。其余更新一律升版本。 */
            db.execSQL("CREATE TRIGGER IF NOT EXISTS trg_" + t + "_upd AFTER UPDATE ON " + t
                    + " WHEN NEW.rev=OLD.rev AND NEW.uid=OLD.uid BEGIN"
                    + " UPDATE rev_seq SET v=v+1 WHERE id=1;"
                    + " UPDATE " + t + " SET rev=(SELECT v FROM rev_seq WHERE id=1),"
                    + " ck=" + ckNew + " WHERE _id=NEW._id; END");
            db.execSQL("CREATE TRIGGER IF NOT EXISTS trg_" + t + "_del AFTER DELETE ON " + t
                    + " BEGIN"
                    + " UPDATE rev_seq SET v=v+1 WHERE id=1;"
                    + " INSERT OR REPLACE INTO tombstones(tbl,uid,ck,rev,ts) VALUES('" + t + "',"
                    + " IFNULL(OLD.uid,''), " + ckOld + ","
                    + " (SELECT v FROM rev_seq WHERE id=1),"
                    + " CAST(strftime('%s','now') AS INTEGER)); END");
        }
    }

    /** 老库补列后的回填：每行一个 uid，rev 先用 _id 占位（都小于后续新版本号），
        ck 按同一套指纹表达式算出来。回填在触发器创建之前跑，不会被重复升版本。 */
    private static void backfillSyncColumns(SQLiteDatabase db) {
        long maxRev = 0;
        for (String[] row : CK_SQL) {
            String t = row[0];
            try { db.execSQL("UPDATE " + t + " SET uid=lower(hex(randomblob(10)))"
                    + " WHERE IFNULL(uid,'')=''"); } catch (Exception ignored) { }
            try { db.execSQL("UPDATE " + t + " SET rev=_id WHERE IFNULL(rev,0)=0"); }
            catch (Exception ignored) { }
            try {
                String ck = String.format(row[1], t, t, t, t, t);
                db.execSQL("UPDATE " + t + " SET ck=" + ck + " WHERE IFNULL(ck,'')=''");
            } catch (Exception ignored) { }
            Cursor c = null;
            try {
                c = db.rawQuery("SELECT COALESCE(MAX(rev),0) FROM " + t, null);
                if (c != null && c.moveToFirst()) maxRev = Math.max(maxRev, c.getLong(0));
            } catch (Exception ignored) { }
            finally { if (c != null) c.close(); }
        }
        try {
            db.execSQL("UPDATE rev_seq SET v=" + Math.max(maxRev, 1) + " WHERE id=1");
        } catch (Exception ignored) { }
    }

    private static String str(Cursor c, int i) { return c.isNull(i) ? "" : c.getString(i); }

    /** 早期无障碍采集误把 uptimeMillis 当挂钟时间落库，会把日期显示成 1970 年。
     *  这里统一规整为新数据兼容的 epoch millis。 */
    static long wallTs(long ts) {
        long now = System.currentTimeMillis();
        if (ts >= 946684800000L && ts <= now + 366L * 86400000L) return ts; // 合法毫秒
        if (ts >= 946684800L && ts < 10000000000L) return ts * 1000L;       // 10 位秒级
        long up = android.os.SystemClock.uptimeMillis();
        return ts > 0 ? Math.max(0L, now - Math.max(0L, up - ts)) : now;    // uptimeMillis 脏数据
    }

    /* ------------------------------------------------------------ events */

    public synchronized long insert(Context c, String pkg, List<String> snapshots,
                                    long startTs, long endTs, int source) {
        if (snapshots == null || snapshots.isEmpty()) return -1L;
        String finalText = snapshots.get(snapshots.size() - 1);
        if (finalText == null) return -1L;
        startTs = wallTs(startTs);
        endTs = wallTs(endTs);
        SQLiteDatabase db = getWritableDatabase();
        long id;
        db.beginTransaction();
        try {
            ContentValues e = new ContentValues();
            e.put("package", pkg);
            e.put("app_name", AppCatalog.label(c, pkg));
            e.put("timestamp", endTs);
            e.put("text", finalText);
            e.put("duration", (int) Math.max(0, Math.min(3600, (endTs - startTs) / 1000)));
            e.put("source", source);
            id = db.insert("events", null, e);
            if (id < 0) { db.endTransaction(); return -1L; }
            long step = snapshots.size() > 1 ? Math.max(1, (endTs - startTs) / snapshots.size()) : 0;
            for (int i = 0; i < snapshots.size(); i++) {
                ContentValues in = new ContentValues();
                in.put("event_id", id);
                in.put("sequence", i);
                in.put("timestamp", startTs + step * i);
                in.put("text", snapshots.get(i) == null ? "" : snapshots.get(i));
                db.insert("inputs", null, in);
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        return id;
    }

    public synchronized void setStar(long id, boolean on) {
        ContentValues v = new ContentValues(); v.put("starred", on ? 1 : 0);
        getWritableDatabase().update("events", v, "_id=?", new String[]{String.valueOf(id)});
    }
    public synchronized void setTags(long id, JSONArray tags) {
        ContentValues v = new ContentValues(); v.put("tags", tags == null ? "" : tags.toString());
        getWritableDatabase().update("events", v, "_id=?", new String[]{String.valueOf(id)});
    }
    public synchronized void setNote(long id, String note) {
        ContentValues v = new ContentValues(); v.put("note", note == null ? "" : note);
        getWritableDatabase().update("events", v, "_id=?", new String[]{String.valueOf(id)});
    }
    /** 收藏（starred）记录受保护，任何删除入口都不能删掉它，除非先取消收藏。 */
    public synchronized void deleteEvent(long id) {
        SQLiteDatabase db = getWritableDatabase();
        /* 先确认不是收藏记录；收藏记录只接受取消收藏，不接受删除。 */
        Cursor c = db.rawQuery("SELECT starred FROM events WHERE _id=?",
                new String[]{String.valueOf(id)});
        boolean starred = false;
        try { if (c != null && c.moveToFirst()) starred = c.getInt(0) == 1; }
        finally { if (c != null) c.close(); }
        if (starred) return;
        db.delete("inputs", "event_id=?", new String[]{String.valueOf(id)});
        db.delete("events", "_id=?", new String[]{String.valueOf(id)});
    }
    public synchronized void deleteEvents(JSONArray ids) {
        for (int i = 0; i < ids.length(); i++) {
            String s = ids.optString(i);
            if (s != null && s.startsWith("db")) {
                try { deleteEvent(Long.parseLong(s.substring(2))); } catch (Exception ignored) {}
            }
        }
    }
    /** 清空记录时保留收藏（与定期清理、最大记录数一致的豁免规则）。 */
    public synchronized void clearEventsKeepStarred() {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("events", "starred = 0 OR starred IS NULL", null);
        db.delete("inputs", "event_id NOT IN (SELECT _id FROM events)", null);
    }
    public synchronized long count() {
        Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM events", null);
        long n = 0;
        if (c != null) { if (c.moveToFirst()) n = c.getLong(0); c.close(); }
        return n;
    }
    public synchronized String lastText(String pkg) {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT text FROM events WHERE package=? ORDER BY timestamp DESC LIMIT 1",
                new String[]{pkg});
        String t = null;
        if (c != null) { if (c.moveToFirst()) t = c.getString(0); c.close(); }
        return t;
    }

    /* ------------------------------------------------------------- clips */

    /** R274：图片 / 文件类型的剪切板记录 —— 只存预览与路径，不把内容本体塞进库。 */
    public synchronized long addClipItem(String kind, String text, String name, long size,
                                         String mime, String thumb, String path) {
        if (kind == null || kind.trim().isEmpty()) kind = "text";
        ContentValues v = new ContentValues();
        v.put("text", text == null ? "" : text);
        v.put("timestamp", System.currentTimeMillis());
        v.put("src", "local");
        v.put("kind", kind);
        v.put("name", name == null ? "" : name);
        v.put("size", size);
        v.put("mime", mime == null ? "" : mime);
        v.put("thumb", thumb == null ? "" : thumb);
        v.put("path", path == null ? "" : path);
        return getWritableDatabase().insert("clips", null, v);
    }

    /** SyncClipboard 附件记录：remote 保存服务端 dataName，供按名单文件下载。 */
    public synchronized long addClipItem(String kind, String text, String name, long size,
                                         String mime, String thumb, String path,
                                         String src, long ts, String remote) {
        ContentValues v = new ContentValues();
        v.put("text", text == null ? "" : text);
        v.put("timestamp", ts <= 0 ? System.currentTimeMillis() : ts);
        v.put("kind", kind == null || kind.isEmpty() ? "text" : kind);
        v.put("name", name == null ? "" : name);
        v.put("size", size);
        v.put("mime", mime == null ? "" : mime);
        v.put("thumb", thumb == null ? "" : thumb);
        v.put("path", path == null ? "" : path);
        v.put("src", src == null ? "" : src);
        v.put("remote", remote == null ? "" : remote);
        return getWritableDatabase().insert("clips", null, v);
    }

    /** R241：按 id 取一条完整记录（图片 / 文件的操作要类型、路径与名称）。 */
    public synchronized JSONObject clipRow(long id) {
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery("SELECT _id,text,timestamp,pinned,src,grp,"
                    + "IFNULL(kind,'text'),IFNULL(name,''),IFNULL(size,0),IFNULL(mime,''),"
                    + "IFNULL(thumb,''),IFNULL(path,''),IFNULL(remote,'') FROM clips WHERE _id=?"
                    + " LIMIT 1", new String[]{String.valueOf(id)});
            if (c != null && c.moveToFirst()) {
                JSONObject o = new JSONObject();
                o.put("id", "c" + c.getLong(0));
                o.put("text", str(c, 1));
                o.put("ts", c.getLong(2));
                o.put("pinned", c.getInt(3) == 1);
                o.put("src", str(c, 4));
                o.put("group", str(c, 5));
                String kind = str(c, 6);
                o.put("kind", kind.isEmpty() ? "text" : kind);
                o.put("name", str(c, 7));
                o.put("size", c.getLong(8));
                o.put("mime", str(c, 9));
                o.put("thumb", str(c, 10));
                o.put("path", str(c, 11));
                o.put("remote", str(c, 12));
                return o;
            }
        } catch (Exception e) { Log.w(TAG, "clipRow: " + e); }
        finally { if (c != null) c.close(); }
        return null;
    }

    /** 手动下载后把落盘路径回填到原记录，避免再次点下载还提示已下载。 */
    public synchronized void setClipPath(long id, String path, long size) {
        ContentValues v = new ContentValues();
        v.put("path", path == null ? "" : path);
        v.put("size", Math.max(0L, size));
        getWritableDatabase().update("clips", v, "_id=?", new String[]{String.valueOf(id)});
    }

    /** 图片下载完成后补一张缩略图，列表里立刻能看到预览。 */
    public synchronized void setClipThumb(long id, String thumb) {
        ContentValues v = new ContentValues();
        v.put("thumb", thumb == null ? "" : thumb);
        getWritableDatabase().update("clips", v, "_id=?", new String[]{String.valueOf(id)});
    }

    public synchronized long addClip(String text, long ts) {
        if (text == null || text.trim().isEmpty()) return -1L;
        SQLiteDatabase db = getWritableDatabase();
        Cursor c = db.rawQuery("SELECT _id FROM clips WHERE text=? ORDER BY timestamp DESC LIMIT 1",
                new String[]{text});
        if (c != null) {
            if (c.moveToFirst()) { long id = c.getLong(0); c.close(); return id; }
            c.close();
        }
        ContentValues v = new ContentValues();
        v.put("text", text); v.put("timestamp", ts); v.put("pinned", 0);
        return db.insert("clips", null, v);
    }
    public synchronized void setClipPin(long id, boolean on) {
        ContentValues v = new ContentValues(); v.put("pinned", on ? 1 : 0);
        getWritableDatabase().update("clips", v, "_id=?", new String[]{String.valueOf(id)});
    }
    /** 剪切板分组。传空串表示「不分组」。 */
    public synchronized void setClipGroup(long id, String grp) {
        ContentValues v = new ContentValues(); v.put("grp", grp == null ? "" : grp);
        getWritableDatabase().update("clips", v, "_id=?", new String[]{String.valueOf(id)});
    }
    /** 把某个分组下的剪切板全部改为不分组，用于删除分组。 */
    public synchronized int clearClipGroup(String grp) {
        if (grp == null || grp.isEmpty()) return 0;
        ContentValues v = new ContentValues(); v.put("grp", "");
        return getWritableDatabase().update("clips", v, "grp=?", new String[]{grp});
    }
    /** 剪切板内容支持就地编辑。 */
    public synchronized void updateClip(long id, String text) {
        ContentValues v = new ContentValues();
        v.put("text", text == null ? "" : text);
        getWritableDatabase().update("clips", v, "_id=?", new String[]{String.valueOf(id)});
    }
    public synchronized void deleteClip(long id) {
        getWritableDatabase().delete("clips", "_id=?", new String[]{String.valueOf(id)});
    }
    public synchronized int clearClips(boolean keepPinned) {
        return getWritableDatabase().delete("clips", keepPinned ? "pinned=0" : null, null);
    }
    public synchronized String clipText(long id) {
        Cursor c = getReadableDatabase().rawQuery("SELECT text FROM clips WHERE _id=?",
                new String[]{String.valueOf(id)});
        String t = "";
        if (c != null) { if (c.moveToFirst()) t = str(c, 0); c.close(); }
        return t;
    }

    /* ---------------------------------------------------------- snippets */

    public synchronized long addSnippet(String text, String group) {
        ContentValues v = new ContentValues();
        v.put("text", text == null ? "" : text);
        v.put("grp", group == null ? "" : group);
        v.put("timestamp", System.currentTimeMillis());
        v.put("sort_order", -System.currentTimeMillis());
        return getWritableDatabase().insert("snippets", null, v);
    }
    public synchronized void updateSnippet(long id, String text, String group) {
        ContentValues v = new ContentValues();
        v.put("text", text == null ? "" : text);
        v.put("grp", group == null ? "" : group);
        getWritableDatabase().update("snippets", v, "_id=?", new String[]{String.valueOf(id)});
    }
    public synchronized void deleteSnippet(long id) {
        getWritableDatabase().delete("snippets", "_id=?", new String[]{String.valueOf(id)});
    }
    public synchronized int clearSnippets() { return getWritableDatabase().delete("snippets", null, null); }
    public synchronized void reorderSnippets(JSONArray ids) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (int i = 0; i < ids.length(); i++) {
                String s = ids.optString(i);
                if (s == null || !s.startsWith("s")) continue;
                try {
                    long id = Long.parseLong(s.substring(1));
                    ContentValues v = new ContentValues(); v.put("sort_order", i);
                    db.update("snippets", v, "_id=?", new String[]{String.valueOf(id)});
                } catch (Exception ignored) {}
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
    public synchronized String snippetText(long id) {
        Cursor c = getReadableDatabase().rawQuery("SELECT text FROM snippets WHERE _id=?",
                new String[]{String.valueOf(id)});
        String t = "";
        if (c != null) { if (c.moveToFirst()) t = str(c, 0); c.close(); }
        return t;
    }

    /* ------------------------------------------------------------- vault */

    private static String firstText(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = o == null ? "" : o.optString(k, "");
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }
    /** 兼容第三方密码管理器 / CSV / 旧备份的字段名与标签格式。 */
    private static JSONObject normalizeVault(JSONObject o) {
        JSONObject x = new JSONObject();
        try {
            x.put("name", firstText(o, "name", "title", "label", "site", "app", "appName"));
            x.put("account", firstText(o, "account", "username", "user", "login", "email"));
            x.put("secret", firstText(o, "secret", "password", "passwd", "pwd", "pass"));
            x.put("note", firstText(o, "note", "notes", "comment", "remarks", "description"));
            x.put("app", firstText(o, "app", "appName", "application"));
            x.put("apppkg", firstText(o, "apppkg", "pkg", "package", "appPackage"));
            x.put("url", firstText(o, "url", "site", "website", "web"));
            x.put("browser", o.optBoolean("browser", false));
            x.put("icon", firstText(o, "icon", "iconUri", "avatar", "appIcon"));
            x.put("favorite", o.optBoolean("favorite", false) || o.optBoolean("starred", false));
            Object t = o.opt("tags");
            JSONArray tags = new JSONArray();
            if (t instanceof JSONArray) tags = (JSONArray) t;
            else if (t instanceof String) {
                for (String p : ((String) t).split("[|;,]"))
                    if (!p.trim().isEmpty()) tags.put(p.trim());
            } else if (o.has("tag")) {
                String one = o.optString("tag", "");
                if (!one.trim().isEmpty()) tags.put(one.trim());
            }
            x.put("tags", tags);
            JSONArray f = o.optJSONArray("fields");
            if (f == null) f = o.optJSONArray("custom_fields");
            x.put("fields", f == null ? new JSONArray() : f);
        } catch (Throwable ignored) { }
        return x;
    }
    public synchronized long addVault(Context c, JSONObject o) throws Exception {
        JSONObject x = normalizeVault(o);
        ContentValues v = new ContentValues();
        v.put("name", x.optString("name", ""));
        v.put("account", x.optString("account", ""));
        v.put("secret", Crypto.encryptVault(c, x.optString("secret", "")));
        v.put("note", x.optString("note", ""));
        v.put("tags", x.optJSONArray("tags") == null ? "[]" : x.optJSONArray("tags").toString());
        v.put("extra", encodeFields(c, cleanFields(x.optJSONArray("fields"))));
        v.put("favorite", x.optBoolean("favorite", false) ? 1 : 0);
        v.put("icon", x.optString("icon", ""));
        v.put("app", x.optString("app", ""));
        v.put("apppkg", x.optString("apppkg", ""));
        v.put("url", x.optString("url", ""));
        v.put("browser", x.optBoolean("browser", false) ? 1 : 0);
        v.put("timestamp", System.currentTimeMillis());
        return getWritableDatabase().insert("vault", null, v);
    }
    /** JSON 数组 / Bitwarden / KeePass CSV / 通用对象，逐条走同一套加密写入。 */
    public synchronized int importVaultText(Context c, String text) throws Exception {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) return 0;
        JSONArray arr;
        if (t.startsWith("[")) {
            arr = flattenBitwarden(new JSONArray(t), null);
        } else if (t.startsWith("{")) {
            JSONObject root = new JSONObject(t);
            /* Bitwarden「加密导出」只有一个 data 字段，本机没有主密码无法解开。 */
            if (root.optBoolean("encrypted", false) || (root.has("data") && !root.has("items")))
                throw new Exception("这是 Bitwarden 的加密导出包，无法直接导入。"
                        + "请在 Bitwarden 中选择「导出 → .json（未加密）」后重试");
            JSONArray items = root.optJSONArray("items");
            if (items != null && looksBitwarden(items)) {
                arr = flattenBitwarden(items, root.optJSONArray("folders"));
            } else {
                JSONArray a = items;
                if (a == null) a = root.optJSONArray("vault");
                if (a == null) a = root.optJSONArray("accounts");
                if (a != null) arr = a; else { arr = new JSONArray(); arr.put(root); }
            }
        } else {
            arr = parseCsvVault(t);
        }
        int n = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject x = arr.optJSONObject(i);
            if (x == null) continue;
            if (addVault(c, x) > 0) n++;
        }
        return n;
    }

    /**
     * 只导出密码本（不含时光轴 / 剪切板 / 通知），明文 JSON 交给上层加密成 .acb。
     * 结构与 importVaultText 的 "vault" 分支完全对应，导入即自洽。
     */
    public synchronized String exportVaultJson(Context c) throws Exception {
        JSONArray arr = new JSONArray();
        Cursor cur = null;
        try {
            cur = getReadableDatabase().rawQuery(
                    "SELECT name,account,secret,note,tags,extra,favorite,app FROM vault "
                            + "ORDER BY favorite DESC, timestamp DESC LIMIT 20000", null);
            while (cur.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("name", str(cur, 0));
                o.put("account", str(cur, 1));
                try { o.put("secret", Crypto.decryptVault(c, str(cur, 2))); }
                catch (Exception e) { o.put("secret", ""); }
                o.put("note", str(cur, 3));
                try { o.put("tags", new JSONArray(str(cur, 4).isEmpty() ? "[]" : str(cur, 4))); }
                catch (Exception bad) { o.put("tags", new JSONArray()); }
                o.put("fields", decodeFields(c, str(cur, 5)));
                o.put("favorite", cur.getInt(6) == 1);
                o.put("appName", str(cur, 7));
                arr.put(o);
            }
        } finally { if (cur != null) cur.close(); }
        return new JSONObject().put("type", "rewind-vault").put("version", 1)
                .put("app", "拾光机").put("vault", arr).toString();
    }

    /** 明文 TXT 导出（制表符分隔，可直接用 Excel / 文本编辑器打开）。 */
    public synchronized String exportVaultTxt(Context c) throws Exception {
        StringBuilder sb = new StringBuilder("\uFEFF名称\t账号\t密码\t备注\t标签\n");
        Cursor cur = null;
        try {
            cur = getReadableDatabase().rawQuery(
                    "SELECT name,account,secret,note,tags FROM vault "
                            + "ORDER BY favorite DESC, timestamp DESC LIMIT 20000", null);
            while (cur.moveToNext()) {
                String secret = "";
                try { secret = Crypto.decryptVault(c, str(cur, 2)); }
                catch (Exception ignored) { }
                sb.append(cell(str(cur, 0))).append('\t')
                        .append(cell(str(cur, 1))).append('\t')
                        .append(cell(secret)).append('\t')
                        .append(cell(str(cur, 3))).append('\t')
                        .append(cell(tagsPlain(str(cur, 4)))).append('\n');
            }
        } finally { if (cur != null) cur.close(); }
        return sb.toString();
    }

    private static String cell(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ');
    }

    private static String tagsPlain(String raw) {
        try {
            JSONArray a = new JSONArray(raw == null || raw.isEmpty() ? "[]" : raw);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length(); i++) {
                if (sb.length() > 0) sb.append(',');
                sb.append(a.optString(i, ""));
            }
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    /* ------------------- Bitwarden / KeePass 结构适配 ------------------- */
    private static boolean looksBitwarden(JSONArray a) {
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            if (o.optJSONObject("login") != null) return true;
            if (o.has("type") && o.has("name") && !o.has("account")) return true;
        }
        return false;
    }

    /**
     * Bitwarden 的账号信息是嵌套结构：
     * {name, type, notes, favorite, folderId, login:{username,password,uris[]}, fields[]}
     * 这里拍平成项目自己的字段模型，密码等敏感值随后仍由 Crypto 加密落库。
     */
    private static JSONArray flattenBitwarden(JSONArray items, JSONArray folders) {
        JSONArray out = new JSONArray();
        java.util.Map<String, String> folderNames = new java.util.HashMap<>();
        if (folders != null) {
            for (int i = 0; i < folders.length(); i++) {
                JSONObject f = folders.optJSONObject(i);
                if (f != null) folderNames.put(f.optString("id", ""), f.optString("name", ""));
            }
        }
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            try {
                JSONObject o = new JSONObject();
                String name = it.optString("name", "");
                o.put("name", name.isEmpty() ? "未命名账号" : name);
                JSONObject login = it.optJSONObject("login");
                String user = "", pass = "", url = "";
                if (login != null) {
                    user = login.optString("username", "");
                    pass = login.optString("password", "");
                    JSONArray uris = login.optJSONArray("uris");
                    if (uris != null && uris.length() > 0) {
                        JSONObject u0 = uris.optJSONObject(0);
                        if (u0 != null) url = u0.optString("uri", "");
                    }
                }
                /* 顶层同名字段（手写的扁平 JSON）也兼容。 */
                if (user.isEmpty()) user = it.optString("username", "");
                if (pass.isEmpty()) pass = it.optString("password", "");
                o.put("account", user);
                o.put("secret", pass);

                StringBuilder note = new StringBuilder(it.optString("notes", ""));
                if (!url.isEmpty()) {
                    if (note.length() > 0) note.append("\n");
                    note.append("网址：").append(url);
                }
                o.put("note", note.toString());
                o.put("favorite", it.optBoolean("favorite", false));

                JSONArray tags = new JSONArray();
                String folderId = it.optString("folderId", "");
                String folderName = folderNames.get(folderId);
                if (folderName == null || folderName.isEmpty()) folderName = it.optString("folder", "");
                if (!folderName.isEmpty()) tags.put(folderName);
                JSONArray itTags = it.optJSONArray("tags");
                if (itTags != null) for (int k = 0; k < itTags.length(); k++) tags.put(itTags.optString(k, ""));
                o.put("tags", tags);

                JSONArray fields = new JSONArray();
                JSONArray src = it.optJSONArray("fields");
                if (src != null) {
                    for (int k = 0; k < src.length(); k++) {
                        JSONObject f = src.optJSONObject(k);
                        if (f == null) continue;
                        String fn = f.optString("name", "");
                        String fv = f.optString("value", "");
                        if (fn.trim().isEmpty() || fv.isEmpty()) continue;
                        JSONObject nf = new JSONObject();
                        nf.put("name", fn);
                        nf.put("value", fv);
                        fields.put(nf);
                    }
                }
                if (fields.length() > 0) o.put("fields", fields);
                out.put(o);
            } catch (Throwable ignored) { }
        }
        return out;
    }

    /** 表头驱动解析：KeePass（Group,Title,Username,Password,URL,Notes）与 Bitwarden CSV 都能对上。 */
    private static JSONArray parseCsvVault(String t) {
        JSONArray arr = new JSONArray();
        String[] lines = t.split("\r?\n");
        if (lines.length == 0) return arr;
        String[] head = csvLine(lines[0]);
        /* 兼容 KeePass 1.x 表头（Account / Login Name / Password / Web Site / Comments）。 */
        int iName = csvCol(head, "title", "name", "account", "account name", "app", "名称", "标题");
        int iUser = csvCol(head, "username", "login_username", "login name", "user", "login", "账号", "用户名");
        int iPass = csvCol(head, "password", "login_password", "pass", "密码");
        int iNote = csvCol(head, "notes", "note", "comments", "comment", "备注");
        int iUrl = csvCol(head, "url", "login_uri", "web site", "website", "网址");
        int iGroup = csvCol(head, "group", "grouping", "folder", "group path", "分组", "文件夹");
        boolean hasHeader = iName >= 0 || iUser >= 0 || iPass >= 0;
        /* 认不出列名时退回 KeePass 的固定列序，避免整份文件被导成「未命名账号」。 */
        if (hasHeader && iName < 0 && iUser < 0 && iPass == 2) {
            iName = 0; iUser = 1; iNote = 4; iUrl = 3;
        }
        int start = hasHeader ? 1 : 0;
        for (int i = start; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;
            String[] p = csvLine(line);
            if (p.length == 0) continue;
            try {
                JSONObject o = new JSONObject();
                String name = at(p, hasHeader ? iName : 0);
                String user = at(p, hasHeader ? iUser : 1);
                String pass = at(p, hasHeader ? iPass : 2);
                String note = at(p, hasHeader ? iNote : 3);
                String url = at(p, iUrl);
                String group = at(p, hasHeader ? iGroup : 4);
                if (name.isEmpty() && user.isEmpty() && pass.isEmpty()) continue;
                o.put("name", name.isEmpty() ? "未命名账号" : name);
                o.put("account", user);
                o.put("secret", pass);
                if (!url.isEmpty()) note = note.isEmpty() ? ("网址：" + url) : (note + "\n网址：" + url);
                o.put("note", note);
                if (!group.isEmpty()) {
                    JSONArray tags = new JSONArray();
                    for (String g : group.split("[|/]")) if (!g.trim().isEmpty()) tags.put(g.trim());
                    o.put("tags", tags);
                }
                arr.put(o);
            } catch (Throwable ignored) { }
        }
        return arr;
    }

    private static int csvCol(String[] head, String... names) {
        for (int i = 0; i < head.length; i++) {
            String h = head[i].trim().toLowerCase().replace("\uFEFF", "");
            for (String n : names) if (h.equals(n)) return i;
        }
        return -1;
    }

    private static String at(String[] row, int idx) {
        if (idx < 0 || idx >= row.length) return "";
        return row[idx].trim();
    }

    private static String[] csvLine(String line) {
        java.util.List<String> out = new java.util.ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; }
                else quoted = !quoted;
            } else if (ch == ',' && !quoted) { out.add(cur.toString().trim()); cur.setLength(0); }
            else cur.append(ch);
        }
        out.add(cur.toString().trim());
        return out.toArray(new String[0]);
    }
    public synchronized void updateVault(Context c, long id, JSONObject o) throws Exception {
        ContentValues v = new ContentValues();
        if (o.has("name")) v.put("name", o.optString("name", ""));
        if (o.has("account")) v.put("account", o.optString("account", ""));
        if (o.has("secret")) v.put("secret", Crypto.encryptVault(c, o.optString("secret", "")));
        if (o.has("note")) v.put("note", o.optString("note", ""));
        if (o.has("tags")) v.put("tags", o.optJSONArray("tags") == null ? "[]" : o.optJSONArray("tags").toString());
        if (o.has("fields")) v.put("extra", encodeFields(c, cleanFields(o.optJSONArray("fields"))));
        if (o.has("favorite")) v.put("favorite", o.optBoolean("favorite", false) ? 1 : 0);
        if (o.has("icon")) v.put("icon", o.optString("icon", ""));
        if (o.has("app")) v.put("app", o.optString("app", ""));
        if (o.has("apppkg")) v.put("apppkg", o.optString("apppkg", ""));
        if (o.has("url")) v.put("url", o.optString("url", ""));
        if (o.has("browser")) v.put("browser", o.optBoolean("browser", false) ? 1 : 0);
        if (v.size() == 0) return;
        getWritableDatabase().update("vault", v, "_id=?", new String[]{String.valueOf(id)});
    }
    public synchronized void deleteVault(long id) {
        getWritableDatabase().delete("vault", "_id=?", new String[]{String.valueOf(id)});
    }
    public synchronized String revealVault(Context c, long id) {
        Cursor cur = getReadableDatabase().rawQuery("SELECT secret FROM vault WHERE _id=?",
                new String[]{String.valueOf(id)});
        String enc = "";
        if (cur != null) { if (cur.moveToFirst()) enc = str(cur, 0); cur.close(); }
        if (enc.isEmpty()) return "";
        try { return Crypto.decryptVault(c, enc); } catch (Exception e) { return ""; }
    }

    /** 自定义字段数组落库前加密；模板字段只保留字段名与顺序，值由加密的固定列承载。 */
    private static final String EXTRA_MARK = "RWVF1:";

    private static JSONArray cleanFields(JSONArray in) {
        JSONArray a = in == null ? new JSONArray() : in;
        for (int i = 0; i < a.length(); i++) {
            JSONObject f = a.optJSONObject(i);
            if (f == null) continue;
            String role = f.optString("role", "custom");
            if (!"custom".equals(role)) {
                try { f.put("v", ""); } catch (Exception ignored) { }
            }
        }
        return a;
    }

    private String encodeFields(Context c, JSONArray fields) {
        String raw = cleanFields(fields).toString();
        if (raw.length() <= 2) return "";
        try { return EXTRA_MARK + Crypto.encryptVault(c, raw); }
        catch (Exception e) { Log.w(TAG, "encodeFields: " + e); return ""; }
    }

    /** 兼容 1.0.0 之前明文保存的 extra；加密数据解密失败时不外泄任何内容。 */
    private JSONArray decodeFields(Context c, String raw) {
        if (raw == null || raw.isEmpty()) return new JSONArray();
        String s = raw;
        if (raw.startsWith(EXTRA_MARK)) {
            try { s = Crypto.decryptVault(c, raw.substring(EXTRA_MARK.length())); }
            catch (Exception e) { return new JSONArray(); }
        }
        try { return cleanFields(new JSONArray(s)); }
        catch (Exception e) { return new JSONArray(); }
    }

    /** 一个可用于填充的密码库条目；score 越小匹配越精确。 */
    public static final class VaultHit {
        public long id;
        public String name = "", account = "";
        public String app = "", icon = "";
        public String url = "", apppkg = "";
        public boolean browser;
        public int score = 9;
        public boolean isDefault, favorite;
        public long lastUsed, ts;
    }

    /** 找出全部匹配条目并排序：精确名称 → 默认 → 最近使用 → 收藏 → 时间。 */
    /* ----------------------------------------------------------------  匹配 */

    /** 统一取列：0=_id 1=name 2=account 3=note 4=tags 5=favorite 6=ts 7=app 8=icon 9=browser 10=url 11=apppkg */
    private static final String V_COLS =
            "SELECT _id,name,account,note,tags,favorite,timestamp,app,icon,browser,url,apppkg FROM vault ";

    private static VaultHit hitOf(Cursor cur, Context c, JSONArray defs, String lastId) {
        VaultHit h = new VaultHit();
        h.id = cur.getLong(0);
        h.name = str(cur, 1); h.account = str(cur, 2);
        h.app = str(cur, 7); h.icon = str(cur, 8);
        h.browser = cur.getInt(9) == 1;
        h.url = str(cur, 10); h.apppkg = str(cur, 11);
        h.favorite = cur.getInt(5) == 1; h.ts = cur.getLong(6);
        String vid = "v" + h.id;
        for (int i = 0; i < defs.length(); i++)
            if (vid.equals(defs.optString(i, ""))) { h.isDefault = true; break; }
        if (vid.equals(lastId)) h.lastUsed = 1L;
        return h;
    }

    private static void sortHits(java.util.List<VaultHit> out) {
        java.util.Collections.sort(out, new java.util.Comparator<VaultHit>() {
            @Override public int compare(VaultHit a, VaultHit b) {
                if (a.score != b.score) return a.score < b.score ? -1 : 1;
                if (a.isDefault != b.isDefault) return a.isDefault ? -1 : 1;
                if (a.lastUsed != b.lastUsed) return a.lastUsed > b.lastUsed ? -1 : 1;
                if (a.favorite != b.favorite) return a.favorite ? -1 : 1;
                return a.ts > b.ts ? -1 : (a.ts == b.ts ? 0 : 1);
            }
        });
    }

    private static String low(String s) {
        return s == null ? "" : s.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 关联应用匹配 —— 账号里显式关联了当前应用。
     *
     * <p>从应用列表里选的关联应用会存包名（apppkg），按包名精确比对；
     * 老数据或手填的应用名没有包名，退回按当前应用名称比对。
     * 同时命中「同名账号」（账号名称 == 当前应用名）的排最前。
     */
    public synchronized java.util.List<VaultHit> matchLinked(Context c, String pkg, String appLabel) {
        java.util.List<VaultHit> out = new java.util.ArrayList<>();
        String lp = low(pkg), ll = low(appLabel);
        if (lp.isEmpty() && ll.isEmpty()) return out;
        String lastId = Prefs.lastFillId(c, ll);
        JSONArray defs = Prefs.vaultDefaults(c);
        Cursor cur = null;
        try {
            cur = getReadableDatabase().rawQuery(V_COLS + "ORDER BY favorite DESC, timestamp DESC LIMIT 300", null);
            while (cur != null && cur.moveToNext()) {
                /* 勾选「浏览器」= 同时支持应用与网页填充，所以这里不再排除 browser 条目。 */
                String hp = low(str(cur, 11)), ha = low(str(cur, 7)), hn = low(str(cur, 1));
                int score;
                if (!lp.isEmpty() && lp.equals(hp)) score = 0;
                else if (hp.isEmpty() && !ll.isEmpty() && (ll.equals(ha) || (!ha.isEmpty()
                        && (ha.contains(ll) || ll.contains(ha))))) score = 1;
                else continue;
                if (!ll.isEmpty() && ll.equals(hn)) score = -1;
                VaultHit h = hitOf(cur, c, defs, lastId);
                h.score = score;
                out.add(h);
            }
        } catch (Exception e) { Log.w(TAG, "matchLinked: " + e); }
        finally { if (cur != null) cur.close(); }
        sortHits(out);
        return out;
    }

    /**
     * 名称匹配 —— 账号没有关联任何应用，按「名称」去对当前应用名。
     * 「浏览器」条目与已关联别的应用的条目都不参与。
     */
    public synchronized java.util.List<VaultHit> matchByName(Context c, String appLabel) {
        java.util.List<VaultHit> out = new java.util.ArrayList<>();
        String ll = low(appLabel);
        if (ll.isEmpty()) return out;
        String lastId = Prefs.lastFillId(c, ll);
        JSONArray defs = Prefs.vaultDefaults(c);
        Cursor cur = null;
        try {
            cur = getReadableDatabase().rawQuery(V_COLS + "ORDER BY favorite DESC, timestamp DESC LIMIT 300", null);
            while (cur != null && cur.moveToNext()) {
                /* browser 条目也允许在应用里按名称填充（勾选浏览器 = 应用 + 网页都用）。 */
                if (!low(str(cur, 11)).isEmpty()) continue;
                String hn = low(str(cur, 1));
                int score;
                if (hn.equals(ll)) score = 2;
                else if (hn.length() >= 2 && (hn.contains(ll) || ll.contains(hn))) score = 3;
                else continue;
                VaultHit h = hitOf(cur, c, defs, lastId);
                h.score = score;
                out.add(h);
            }
        } catch (Exception e) { Log.w(TAG, "matchByName: " + e); }
        finally { if (cur != null) cur.close(); }
        sortHits(out);
        return out;
    }

    /** 库里是否有「浏览器」条目。没有就不必读屏幕文字，省一次无障碍遍历。 */
    public synchronized boolean hasBrowserAccounts() {
        Cursor cur = null;
        try {
            cur = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM vault WHERE browser=1", null);
            if (cur != null && cur.moveToFirst()) return cur.getInt(0) > 0;
        } catch (Throwable ignored) { }
        finally { if (cur != null) cur.close(); }
        return false;
    }

    /**
     * 浏览器页面匹配 —— 只用「浏览器」条目，且只用它的「网址」「名称」两个字段，
     * 依次与无障碍读到的屏幕文字做完整匹配（字段内容整体出现在屏幕文字里才算命中）。
     *
     * <p>浏览器打开网页后，顶部有时显示站点名、有时显示网址，所以网址与名称都要比；
     * 网址额外去一次协议与 www. 前缀，页面上常常只显示域名。
     */
    public synchronized java.util.List<VaultHit> matchBrowserCandidates(Context c, String screenText) {
        java.util.List<VaultHit> out = new java.util.ArrayList<>();
        String screen = low(screenText);
        if (screen.isEmpty()) return out;
        JSONArray defs = Prefs.vaultDefaults(c);
        Cursor cur = null;
        try {
            cur = getReadableDatabase().rawQuery(V_COLS + "WHERE browser=1 "
                    + "ORDER BY favorite DESC, timestamp DESC LIMIT 300", null);
            while (cur != null && cur.moveToNext()) {
                String url = low(str(cur, 10)), name = low(str(cur, 1));
                int score = -1;
                if (!url.isEmpty()) {
                    if (screen.contains(url)) score = 0;
                    else {
                        String host = url.replaceFirst("(?i)^https?://", "")
                                .replaceFirst("(?i)^www\\.", "");
                        int slash = host.indexOf('/');
                        if (slash > 0) host = host.substring(0, slash);
                        if (host.length() >= 4 && screen.contains(host)) score = 0;
                    }
                }
                if (score < 0 && name.length() >= 2 && screen.contains(name)) score = 1;
                if (score < 0) continue;
                VaultHit h = hitOf(cur, c, defs, Prefs.lastFillId(c, name));
                h.browser = true;
                h.score = score;
                out.add(h);
            }
        } catch (Exception e) { Log.w(TAG, "matchBrowserCandidates: " + e); }
        finally { if (cur != null) cur.close(); }
        sortHits(out);
        return out;
    }

    /** 取出指定条目的 {名称, 账号, 明文密码}；明文只在真正填充时解密。 */
    public synchronized String[] vaultById(Context c, long id) {
        String name = "", account = "";
        Cursor cur = null;
        try {
            cur = getReadableDatabase().rawQuery("SELECT name,account FROM vault WHERE _id=?",
                    new String[]{String.valueOf(id)});
            if (cur != null && cur.moveToFirst()) { name = str(cur, 0); account = str(cur, 1); }
        } catch (Exception e) { Log.w(TAG, "vaultById: " + e); }
        finally { if (cur != null) cur.close(); }
        return new String[]{name, account, revealVault(c, id)};
    }

    /** 兼容旧调用：返回排序后的第一个匹配。 */
    public synchronized String[] matchVault(Context c, String appLabel) {
        java.util.List<VaultHit> hits = matchByName(c, appLabel);
        if (hits.isEmpty()) return null;
        String[] v = vaultById(c, hits.get(0).id);
        return new String[]{v[0], v[1], v[2]};
    }

    /** 无障碍服务尚未回调窗口状态时的兜底：取最近一条「真实应用」记录。
     *  系统界面/桌面/输入法不参与账号填充的应用名匹配。 */
    public synchronized String lastPackage() {
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery(
                    "SELECT package FROM events ORDER BY timestamp DESC LIMIT 30", null);
            while (c != null && c.moveToNext()) {
                String p = str(c, 0);
                if (p.isEmpty()) continue;
                String l = p.toLowerCase(java.util.Locale.ROOT);
                if (l.equals("android") || l.contains("systemui") || l.contains("launcher")
                        || l.contains("inputmethod") || l.endsWith(".ime")) continue;
                return p;
            }
        } catch (Exception ignored) { }
        finally { if (c != null) c.close(); }
        return "";
    }

    /** 删除片段分组：只清空分组字段，片段内容全部保留。 */
    public synchronized int removeSnippetGroup(String group) {
        if (group == null || group.isEmpty()) return 0;
        android.content.ContentValues v = new android.content.ContentValues();
        v.put("group", "");
        return getWritableDatabase().update("snippets", v, "group=?", new String[]{group});
    }

    /** 删除密码库标签：只从各条目的标签数组中移除，账号资料全部保留。 */
    public synchronized int removeVaultTag(String tag) {
        if (tag == null || tag.isEmpty()) return 0;
        int n = 0;
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery("SELECT _id,tags FROM vault", null);
            java.util.List<Object[]> pending = new java.util.ArrayList<>();
            while (c != null && c.moveToNext()) {
                String raw = str(c, 1);
                if (raw.isEmpty() || !raw.contains(tag)) continue;
                try {
                    JSONArray arr = new JSONArray(raw);
                    JSONArray out = new JSONArray();
                    boolean changed = false;
                    for (int i = 0; i < arr.length(); i++) {
                        String t = arr.optString(i, "");
                        if (tag.equals(t)) { changed = true; continue; }
                        out.put(t);
                    }
                    if (changed) pending.add(new Object[]{c.getLong(0), out.toString()});
                } catch (Exception ignored) { }
            }
            if (c != null) c.close(); c = null;
            for (Object[] row : pending) {
                android.content.ContentValues v = new android.content.ContentValues();
                v.put("tags", (String) row[1]);
                getWritableDatabase().update("vault", v, "_id=?",
                        new String[]{String.valueOf(row[0])});
                n++;
            }
        } catch (Exception e) { Log.w(TAG, "removeVaultTag: " + e); }
        finally { if (c != null) c.close(); }
        return n;
    }

    /* ------------------------------------------------------ notifications */

    public synchronized long addNotification(String pkg, String title, String text,
                                             String category, long ts) {
        if ((title == null || title.isEmpty()) && (text == null || text.isEmpty())) return -1L;
        SQLiteDatabase db = getWritableDatabase();
        Cursor c = db.rawQuery("SELECT _id,timestamp FROM notifications WHERE package=? AND title=? "
                + "AND text=? ORDER BY timestamp DESC LIMIT 1", new String[]{pkg, title, text});
        if (c != null) {
            if (c.moveToFirst() && ts - c.getLong(1) < 10_000L) { c.close(); return -1L; }
            c.close();
        }
        ContentValues v = new ContentValues();
        v.put("package", pkg == null ? "" : pkg);
        v.put("title", title == null ? "" : title);
        v.put("text", text == null ? "" : text);
        v.put("category", category == null ? "other" : category);
        v.put("timestamp", ts);
        v.put("is_read", 0);
        return db.insert("notifications", null, v);
    }
    public synchronized void deleteNotification(long id) {
        getWritableDatabase().delete("notifications", "_id=?", new String[]{String.valueOf(id)});
    }
    public synchronized int clearNotifications() {
        return getWritableDatabase().delete("notifications", null, null);
    }
    public synchronized String notificationText(long id) {
        Cursor c = getReadableDatabase().rawQuery("SELECT title || '\n' || text FROM notifications WHERE _id=?",
                new String[]{String.valueOf(id)});
        String t = "";
        if (c != null) { if (c.moveToFirst()) t = str(c, 0); c.close(); }
        return t;
    }

    /** {title, body, package} — used when restoring a notification to the shade. */
    public synchronized String[] notificationDetail(long id) {
        String[] out = {"", "", ""};
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery(
                    "SELECT title,text,package FROM notifications WHERE _id=?",
                    new String[]{String.valueOf(id)});
            if (c != null && c.moveToFirst()) {
                out[0] = str(c, 0); out[1] = str(c, 1); out[2] = str(c, 2);
            }
        } catch (Exception ignored) { }
        finally { if (c != null) c.close(); }
        return out;
    }

    public synchronized int deleteSnippets(JSONArray ids) {
        int n = 0;
        if (ids == null) return 0;
        for (int i = 0; i < ids.length(); i++) {
            long id = parseId(ids.optString(i), "s");
            if (id > 0) n += getWritableDatabase().delete("snippets", "_id=?",
                    new String[]{String.valueOf(id)});
        }
        return n;
    }
    public synchronized int moveSnippets(JSONArray ids, String group) {
        int n = 0;
        if (ids == null) return 0;
        ContentValues v = new ContentValues();
        v.put("grp", group == null ? "" : group);
        for (int i = 0; i < ids.length(); i++) {
            long id = parseId(ids.optString(i), "s");
            if (id > 0) n += getWritableDatabase().update("snippets", v, "_id=?",
                    new String[]{String.valueOf(id)});
        }
        return n;
    }
    public synchronized int deleteNotifications(JSONArray ids) {
        int n = 0;
        if (ids == null) return 0;
        for (int i = 0; i < ids.length(); i++) {
            long id = parseId(ids.optString(i), "n");
            if (id > 0) n += getWritableDatabase().delete("notifications", "_id=?",
                    new String[]{String.valueOf(id)});
        }
        return n;
    }
    /** 网页端「清空全部通知」。 */
    public synchronized int deleteAllNotifications() {
        try { return getWritableDatabase().delete("notifications", null, null); }
        catch (Throwable t) { return 0; }
    }

    private static long parseId(String s, String prefix) {
        if (s == null || !s.startsWith(prefix)) return -1L;
        try { return Long.parseLong(s.substring(prefix.length())); }
        catch (Exception e) { return -1L; }
    }

    /* ------------------------------------------------------------ cleanup */

    public synchronized int cleanup(int days, boolean starExempt) {
        if (days <= 0) return 0;
        long cut = System.currentTimeMillis() - days * 86_400_000L;
        SQLiteDatabase db = getWritableDatabase();
        int n = 0;
        db.beginTransaction();
        try {
            String cond = "timestamp < " + cut + (starExempt ? " AND starred = 0" : "");
            db.execSQL("DELETE FROM inputs WHERE event_id IN (SELECT _id FROM events WHERE " + cond + ")");
            n += db.delete("events", cond, null);
            n += db.delete("notifications", "timestamp < " + cut, null);
            n += db.delete("clips", "pinned = 0 AND timestamp < " + cut, null);
            db.setTransactionSuccessful();
        } catch (Exception e) { Log.w(TAG, "cleanup: " + e); }
        finally { db.endTransaction(); }
        return n;
    }

    public synchronized int enforceMax(int max) {
        if (max <= 0) return 0;
        SQLiteDatabase db = getWritableDatabase();
        return trimTable(db, "events", max, "starred = 0", true);
    }

    /** 「最大记录数」分别作用于时光轴、剪切板、通知笺；拾光库(starred)豁免。 */
    public synchronized int enforceMaxCats(Context c) {
        SQLiteDatabase db = getWritableDatabase();
        int n = 0;
        n += trimTable(db, "events", Prefs.maxRecords(), "starred = 0", true);
        n += trimTable(db, "clips", Prefs.maxRecordsClips(), null, false);
        n += trimTable(db, "notifications", Prefs.maxRecordsNotifs(), null, false);
        return n;
    }

    private int trimTable(SQLiteDatabase db, String table, int max,
                          String where, boolean withInputs) {
        if (max <= 0) return 0;
        Cursor c = null;
        long total = 0L;
        try {
            c = db.rawQuery("SELECT COUNT(*) FROM " + table
                    + (where == null ? "" : " WHERE " + where), null);
            if (c != null && c.moveToFirst()) total = c.getLong(0);
        } catch (Throwable t) {
            return 0;
        } finally { if (c != null) c.close(); }
        long extra = total - max;
        if (extra <= 0) return 0;
        String cond = "_id IN (SELECT _id FROM " + table
                + (where == null ? "" : " WHERE " + where)
                + " ORDER BY timestamp ASC LIMIT " + extra + ")";
        try {
            if (withInputs)
                db.execSQL("DELETE FROM inputs WHERE event_id IN (SELECT _id FROM "
                        + table + " WHERE " + cond + ")");
            return db.delete(table, cond, null);
        } catch (Throwable t) {
            Log.w(TAG, "trimTable " + table + ": " + t);
            return 0;
        }
    }

    public synchronized int cleanupCount(int days) {
        if (days <= 0) return 0;
        long cut = System.currentTimeMillis() - days * 86_400_000L;
        Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM events WHERE timestamp < "
                + cut + " AND starred = 0", null);
        int n = 0;
        if (c != null) { if (c.moveToFirst()) n = c.getInt(0); c.close(); }
        return n;
    }

    public synchronized void clearAll() {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("inputs", null, null);
        db.delete("events", null, null);
        db.delete("clips", null, null);
        db.delete("notifications", null, null);
    }

    /* ------------------------------------------------------------- read */

    private JSONArray readEvents(SQLiteDatabase db, List<Long> ids, Set<String> packages) {
        JSONArray out = new JSONArray();
        Cursor cur = null;
        try {
            cur = db.rawQuery("SELECT _id,package,timestamp,text,duration,starred,tags,note,source,src "
                    + "FROM events ORDER BY timestamp DESC LIMIT " + MAX_ROWS, null);
            while (cur.moveToNext()) {
                JSONObject r = new JSONObject();
                long id = cur.getLong(0);
                String pkg = str(cur, 1);
                r.put("id", "db" + id);
                r.put("app", AppCatalog.idFor(pkg));
                r.put("ts", wallTs(cur.getLong(2)));
                r.put("text", str(cur, 3));
                r.put("duration", cur.getInt(4));
                r.put("starred", cur.getInt(5) == 1);
                try { r.put("tags", new JSONArray(str(cur, 6).isEmpty() ? "[]" : str(cur, 6))); }
                catch (Exception bad) { r.put("tags", new JSONArray()); }
                r.put("note", str(cur, 7));
                r.put("source", cur.getInt(8));
                r.put("src", str(cur, 9));
                out.put(r); ids.add(id); packages.add(pkg);
            }
        } catch (Exception e) { Log.w(TAG, "readEvents: " + e); }
        finally { if (cur != null) cur.close(); }

        Map<Long, JSONArray> snaps = new HashMap<>();
        for (int start = 0; start < ids.size(); start += 400) {
            List<Long> chunk = ids.subList(start, Math.min(ids.size(), start + 400));
            StringBuilder ph = new StringBuilder();
            String[] args = new String[chunk.size()];
            for (int i = 0; i < chunk.size(); i++) {
                if (i > 0) ph.append(',');
                ph.append('?'); args[i] = String.valueOf(chunk.get(i));
            }
            Cursor ic = null;
            try {
                ic = db.rawQuery("SELECT event_id,text FROM inputs WHERE event_id IN ("
                        + ph + ") ORDER BY event_id, sequence", args);
                while (ic.moveToNext()) {
                    long k = ic.getLong(0);
                    JSONArray a = snaps.get(k);
                    if (a == null) { a = new JSONArray(); snaps.put(k, a); }
                    a.put(str(ic, 1));
                }
            } catch (Exception e) { Log.w(TAG, "snapshots: " + e); }
            finally { if (ic != null) ic.close(); }
        }
        for (int i = 0; i < out.length(); i++) {
            try {
                JSONObject r = out.optJSONObject(i);
                JSONArray v = snaps.get(Long.parseLong(r.optString("id").substring(2)));
                if (v == null || v.length() == 0) { v = new JSONArray(); v.put(r.optString("text")); }
                r.put("versions", v);
            } catch (Exception ignored) {}
        }
        return out;
    }

    private JSONArray readClips(SQLiteDatabase db) {
        JSONArray a = new JSONArray(); Cursor c = null;
        try {
            c = db.rawQuery("SELECT _id,text,timestamp,pinned,src,grp,"
                    + "IFNULL(kind,'text'),IFNULL(name,''),IFNULL(size,0),IFNULL(mime,''),"
                    + "IFNULL(thumb,''),IFNULL(path,'') FROM clips ORDER BY timestamp DESC LIMIT 20000", null);
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", "c" + c.getLong(0)); o.put("text", str(c, 1));
                o.put("ts", c.getLong(2)); o.put("pinned", c.getInt(3) == 1);
                o.put("src", str(c, 4));
                o.put("group", str(c, 5));
                o.put("kind", str(c, 6)); o.put("name", str(c, 7));
                o.put("size", c.getLong(8)); o.put("mime", str(c, 9));
                o.put("thumb", str(c, 10)); o.put("path", str(c, 11));
                a.put(o);
            }
        } catch (Exception e) { Log.w(TAG, "clips: " + e); }
        finally { if (c != null) c.close(); }
        return a;
    }

    private JSONArray readSnippets(SQLiteDatabase db) {
        JSONArray a = new JSONArray(); Cursor c = null;
        try {
            c = db.rawQuery("SELECT _id,text,grp,timestamp,sort_order,src,tags FROM snippets "
                    + "ORDER BY sort_order ASC, timestamp DESC LIMIT 20000", null);
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", "s" + c.getLong(0)); o.put("text", str(c, 1));
                o.put("group", str(c, 2)); o.put("ts", c.getLong(3)); o.put("order", c.getInt(4));
                o.put("src", str(c, 5));
                try { o.put("tags", new JSONArray(str(c, 6).isEmpty() ? "[]" : str(c, 6))); }
                catch (Exception bad) { o.put("tags", new JSONArray()); }
                a.put(o);
            }
        } catch (Exception e) { Log.w(TAG, "snippets: " + e); }
        finally { if (c != null) c.close(); }
        return a;
    }

    private JSONArray readVault(SQLiteDatabase db, boolean withSecrets, Context c) {
        JSONArray a = new JSONArray(); Cursor cur = null;
        try {
            cur = db.rawQuery("SELECT _id,name,account,secret,note,tags,extra,favorite,timestamp,src,icon,app,"
                    + "browser,url,apppkg FROM vault ORDER BY favorite DESC, timestamp DESC LIMIT 20000", null);
            while (cur.moveToNext()) {
                JSONObject o = new JSONObject();
                long id = cur.getLong(0);
                o.put("id", "v" + id); o.put("name", str(cur, 1)); o.put("account", str(cur, 2));
                if (withSecrets) {
                    try { o.put("secret", Crypto.decryptVault(c, str(cur, 3))); }
                    catch (Exception e) { o.put("secret", ""); }
                } else o.put("secret", "");
                o.put("note", str(cur, 4));
                try { o.put("tags", new JSONArray(str(cur, 5).isEmpty() ? "[]" : str(cur, 5))); }
                catch (Exception bad) { o.put("tags", new JSONArray()); }
                o.put("fields", decodeFields(c, str(cur, 6)));
                o.put("favorite", cur.getInt(7) == 1); o.put("ts", cur.getLong(8));
                o.put("src", str(cur, 9)); o.put("icon", str(cur, 10));
                o.put("app", str(cur, 11));
                o.put("browser", cur.getInt(12) == 1);
                o.put("apppkg", str(cur, 14));
                o.put("url", str(cur, 13));
                a.put(o);
            }
        } catch (Exception e) { Log.w(TAG, "vault: " + e); }
        finally { if (cur != null) cur.close(); }
        return a;
    }

    /* ----------------------------------------------------------- bookmarks */

    private JSONArray readBookmarks(SQLiteDatabase db) {
        JSONArray a = new JSONArray(); Cursor cur = null;
        try {
            cur = db.rawQuery("SELECT _id,title,url,folder,tags,summary,timestamp,src,"
                    + "is_read,favicon,created_at,snapshot "
                    + "FROM bookmarks ORDER BY folder COLLATE NOCASE, sort_order, timestamp DESC LIMIT 20000", null);
            while (cur.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", "b" + cur.getLong(0));
                o.put("title", str(cur, 1)); o.put("url", str(cur, 2));
                o.put("folder", str(cur, 3));
                try { o.put("tags", new JSONArray(str(cur, 4).isEmpty() ? "[]" : str(cur, 4))); }
                catch (Exception bad) { o.put("tags", new JSONArray()); }
                o.put("summary", str(cur, 5));
                o.put("ts", cur.getLong(6)); o.put("src", str(cur, 7));
                o.put("read", cur.getInt(8) == 1);
                o.put("favicon", str(cur, 9));
                long created = cur.getLong(10);
                o.put("createdAt", created > 0 ? created : cur.getLong(6));
                String snap = str(cur, 11);
                o.put("snapshot", snap);
                o.put("snapName", snap.isEmpty() ? "" : new java.io.File(snap).getName());
                a.put(o);
            }
        } catch (Exception e) { Log.w(TAG, "bookmarks: " + e); }
        finally { if (cur != null) cur.close(); }
        return a;
    }

    /* ================================================  增量同步 */

    /** 同步专用读取：带 uid / rev / ck，并且只取 rev > since 的行。
     *  和 UI 用的 readXxx 分开，是因为 ck 里含正文，塞进 UI 负载会白白翻倍。 */
    private JSONArray sEvents(SQLiteDatabase db, long since) {
        JSONArray out = new JSONArray();
        List<Long> ids = new ArrayList<>();
        Cursor cur = null;
        try {
            cur = db.rawQuery("SELECT _id,package,timestamp,text,duration,starred,tags,note,source,"
                    + "src,uid,rev,ck FROM events WHERE rev>? ORDER BY rev ASC LIMIT " + MAX_ROWS,
                    new String[]{String.valueOf(since)});
            while (cur.moveToNext()) {
                JSONObject r = new JSONObject();
                long id = cur.getLong(0);
                r.put("id", "db" + id);
                r.put("app", AppCatalog.idFor(str(cur, 1)));
                r.put("ts", wallTs(cur.getLong(2)));
                r.put("text", str(cur, 3));
                r.put("duration", cur.getInt(4));
                r.put("starred", cur.getInt(5) == 1);
                try { r.put("tags", new JSONArray(str(cur, 6).isEmpty() ? "[]" : str(cur, 6))); }
                catch (Exception bad) { r.put("tags", new JSONArray()); }
                r.put("note", str(cur, 7));
                r.put("source", cur.getInt(8));
                r.put("src", str(cur, 9));
                r.put("uid", str(cur, 10));
                r.put("rev", cur.getLong(11));
                r.put("ck", str(cur, 12));
                out.put(r); ids.add(id);
            }
        } catch (Exception e) { Log.w(TAG, "sEvents: " + e); }
        finally { if (cur != null) cur.close(); }

        /* 逐帧回放的历史帧存在 inputs 表，同步时必须一起带走 */
        Map<Long, JSONArray> snaps = new HashMap<>();
        for (int start = 0; start < ids.size(); start += 400) {
            List<Long> chunk = ids.subList(start, Math.min(ids.size(), start + 400));
            StringBuilder ph = new StringBuilder();
            String[] args = new String[chunk.size()];
            for (int i = 0; i < chunk.size(); i++) {
                if (i > 0) ph.append(',');
                ph.append('?'); args[i] = String.valueOf(chunk.get(i));
            }
            Cursor ic = null;
            try {
                ic = db.rawQuery("SELECT event_id,text FROM inputs WHERE event_id IN ("
                        + ph + ") ORDER BY event_id, sequence", args);
                while (ic.moveToNext()) {
                    long k = ic.getLong(0);
                    JSONArray a = snaps.get(k);
                    if (a == null) { a = new JSONArray(); snaps.put(k, a); }
                    a.put(str(ic, 1));
                }
            } catch (Exception e) { Log.w(TAG, "sEvents snaps: " + e); }
            finally { if (ic != null) ic.close(); }
        }
        for (int i = 0; i < out.length(); i++) {
            try {
                JSONObject r = out.optJSONObject(i);
                JSONArray v = snaps.get(Long.parseLong(r.optString("id").substring(2)));
                if (v == null || v.length() == 0) { v = new JSONArray(); v.put(r.optString("text")); }
                r.put("versions", v);
            } catch (Exception ignored) { }
        }
        return out;
    }

    private JSONArray sClips(SQLiteDatabase db, long since) {
        JSONArray a = new JSONArray(); Cursor c = null;
        try {
            c = db.rawQuery("SELECT _id,text,timestamp,pinned,src,grp,uid,rev,ck FROM clips"
                    + " WHERE rev>? ORDER BY rev ASC LIMIT 20000",
                    new String[]{String.valueOf(since)});
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", "c" + c.getLong(0)); o.put("text", str(c, 1));
                o.put("ts", c.getLong(2)); o.put("pinned", c.getInt(3) == 1);
                o.put("src", str(c, 4)); o.put("group", str(c, 5));
                o.put("uid", str(c, 6)); o.put("rev", c.getLong(7)); o.put("ck", str(c, 8));
                a.put(o);
            }
        } catch (Exception e) { Log.w(TAG, "sClips: " + e); }
        finally { if (c != null) c.close(); }
        return a;
    }

    private JSONArray sSnippets(SQLiteDatabase db, long since) {
        JSONArray a = new JSONArray(); Cursor c = null;
        try {
            c = db.rawQuery("SELECT _id,text,grp,timestamp,sort_order,src,tags,uid,rev,ck"
                    + " FROM snippets WHERE rev>? ORDER BY rev ASC LIMIT 20000",
                    new String[]{String.valueOf(since)});
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", "s" + c.getLong(0)); o.put("text", str(c, 1));
                o.put("group", str(c, 2)); o.put("ts", c.getLong(3)); o.put("order", c.getInt(4));
                o.put("src", str(c, 5));
                try { o.put("tags", new JSONArray(str(c, 6).isEmpty() ? "[]" : str(c, 6))); }
                catch (Exception bad) { o.put("tags", new JSONArray()); }
                o.put("uid", str(c, 7)); o.put("rev", c.getLong(8)); o.put("ck", str(c, 9));
                a.put(o);
            }
        } catch (Exception e) { Log.w(TAG, "sSnippets: " + e); }
        finally { if (c != null) c.close(); }
        return a;
    }

    private JSONArray sVault(SQLiteDatabase db, Context c, long since) {
        JSONArray a = new JSONArray(); Cursor cur = null;
        try {
            cur = db.rawQuery("SELECT _id,name,account,secret,note,tags,extra,favorite,timestamp,"
                    + "src,icon,app,browser,url,apppkg,uid,rev,ck FROM vault WHERE rev>?"
                    + " ORDER BY rev ASC LIMIT 20000", new String[]{String.valueOf(since)});
            while (cur.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", "v" + cur.getLong(0));
                o.put("name", str(cur, 1)); o.put("account", str(cur, 2));
                try { o.put("secret", Crypto.decryptVault(c, str(cur, 3))); }
                catch (Exception e) { o.put("secret", ""); }
                o.put("note", str(cur, 4));
                try { o.put("tags", new JSONArray(str(cur, 5).isEmpty() ? "[]" : str(cur, 5))); }
                catch (Exception bad) { o.put("tags", new JSONArray()); }
                o.put("fields", decodeFields(c, str(cur, 6)));
                o.put("favorite", cur.getInt(7) == 1);
                o.put("ts", cur.getLong(8)); o.put("src", str(cur, 9));
                o.put("icon", str(cur, 10)); o.put("app", str(cur, 11));
                o.put("browser", cur.getInt(12) == 1);
                o.put("url", str(cur, 13)); o.put("apppkg", str(cur, 14));
                o.put("uid", str(cur, 15)); o.put("rev", cur.getLong(16));
                o.put("ck", str(cur, 17));
                a.put(o);
            }
        } catch (Exception e) { Log.w(TAG, "sVault: " + e); }
        finally { if (cur != null) cur.close(); }
        return a;
    }

    private JSONArray sNotifications(SQLiteDatabase db, Context ctx, long since) {
        JSONArray a = new JSONArray(); Cursor c = null;
        try {
            c = db.rawQuery("SELECT _id,package,title,text,category,timestamp,is_read,src,"
                    + "uid,rev,ck FROM notifications WHERE rev>? ORDER BY rev ASC LIMIT 20000",
                    new String[]{String.valueOf(since)});
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                String pkg = str(c, 1);
                o.put("id", "n" + c.getLong(0));
                o.put("app", AppCatalog.idFor(pkg)); o.put("pkg", pkg);
                o.put("icon", AppCatalog.icon(ctx, pkg));
                o.put("title", str(c, 2)); o.put("text", str(c, 3));
                o.put("category", str(c, 4)); o.put("ts", c.getLong(5));
                o.put("read", c.getInt(6) == 1); o.put("src", str(c, 7));
                o.put("uid", str(c, 8)); o.put("rev", c.getLong(9)); o.put("ck", str(c, 10));
                a.put(o);
            }
        } catch (Exception e) { Log.w(TAG, "sNotifications: " + e); }
        finally { if (c != null) c.close(); }
        return a;
    }

    private JSONArray sBookmarks(SQLiteDatabase db, long since) {
        JSONArray a = new JSONArray(); Cursor cur = null;
        try {
            cur = db.rawQuery("SELECT _id,title,url,folder,tags,summary,timestamp,src,is_read,"
                    + "favicon,created_at,snapshot,uid,rev,ck FROM bookmarks WHERE rev>?"
                    + " ORDER BY rev ASC LIMIT 20000", new String[]{String.valueOf(since)});
            while (cur.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", "b" + cur.getLong(0));
                o.put("title", str(cur, 1)); o.put("url", str(cur, 2));
                o.put("folder", str(cur, 3));
                try { o.put("tags", new JSONArray(str(cur, 4).isEmpty() ? "[]" : str(cur, 4))); }
                catch (Exception bad) { o.put("tags", new JSONArray()); }
                o.put("summary", str(cur, 5));
                o.put("ts", cur.getLong(6)); o.put("src", str(cur, 7));
                o.put("read", cur.getInt(8) == 1);
                o.put("favicon", str(cur, 9));
                long created = cur.getLong(10);
                o.put("createdAt", created > 0 ? created : cur.getLong(6));
                String snap = str(cur, 11);
                o.put("snapshot", snap);
                o.put("snapName", snap.isEmpty() ? "" : new java.io.File(snap).getName());
                o.put("uid", str(cur, 12)); o.put("rev", cur.getLong(13));
                o.put("ck", str(cur, 14));
                a.put(o);
            }
        } catch (Exception e) { Log.w(TAG, "sBookmarks: " + e); }
        finally { if (cur != null) cur.close(); }
        return a;
    }

    /** 某个类别对应的表名，墓碑按表记录，发出去时再翻回类别。 */
    private static String catOfTable(String tbl) {
        if ("events".equals(tbl)) return "timeline";
        if ("clips".equals(tbl)) return "clipboard";
        return tbl;
    }

    private static long maxRevOf(JSONArray a, long floor) {
        long m = floor;
        if (a == null) return m;
        for (int i = 0; i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (x != null) m = Math.max(m, x.optLong("rev", 0L));
        }
        return m;
    }

    /**
     * 按「只发变化」组装同步载荷。
     *
     * @param allowed 本机这次要发的类别（已经按项目开关与推送方向过滤）
     * @param since   每个类别的上次水位；缺省 0 表示全量
     * @return 只含 allowed 类别的数组、tomb 墓碑清单、maxRev 每个类别这次发到的版本号
     */
    public synchronized JSONObject syncDelta(Context c, JSONObject allowed, JSONObject since) {
        JSONObject out = new JSONObject();
        JSONObject maxRev = new JSONObject();
        JSONObject sinceObj = since == null ? new JSONObject() : since;
        SQLiteDatabase db = getReadableDatabase();
        boolean tl = allowed.optBoolean("timeline", false);
        boolean st = allowed.optBoolean("starred", false);
        try {
            if (tl || st) {
                long base = Math.min(
                        tl ? sinceObj.optLong("timeline", 0L) : Long.MAX_VALUE,
                        st ? sinceObj.optLong("starred", 0L) : Long.MAX_VALUE);
                JSONArray rows = sEvents(db, base), pick = new JSONArray();
                long mTl = sinceObj.optLong("timeline", 0L), mSt = sinceObj.optLong("starred", 0L);
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject x = rows.optJSONObject(i);
                    if (x == null) continue;
                    boolean star = x.optBoolean("starred", false);
                    if (star && !st) continue;
                    if (!star && !tl) continue;
                    pick.put(x);
                    long r = x.optLong("rev", 0L);
                    if (star) mSt = Math.max(mSt, r); else mTl = Math.max(mTl, r);
                }
                out.put("records", pick);
                if (tl) maxRev.put("timeline", mTl);
                if (st) maxRev.put("starred", mSt);
            }
            if (allowed.optBoolean("clipboard", false)) {
                long s0 = sinceObj.optLong("clipboard", 0L);
                JSONArray rows = sClips(db, s0);
                out.put("clips", rows);
                maxRev.put("clipboard", maxRevOf(rows, s0));
            }
            if (allowed.optBoolean("snippets", false)) {
                long s0 = sinceObj.optLong("snippets", 0L);
                JSONArray rows = sSnippets(db, s0);
                out.put("snippets", rows);
                maxRev.put("snippets", maxRevOf(rows, s0));
            }
            if (allowed.optBoolean("vault", false)) {
                long s0 = sinceObj.optLong("vault", 0L);
                JSONArray rows = sVault(db, c, s0);
                out.put("vault", rows);
                maxRev.put("vault", maxRevOf(rows, s0));
            }
            if (allowed.optBoolean("notifications", false)) {
                long s0 = sinceObj.optLong("notifications", 0L);
                JSONArray rows = sNotifications(db, c, s0);
                out.put("notifications", rows);
                maxRev.put("notifications", maxRevOf(rows, s0));
            }
            if (allowed.optBoolean("bookmarks", false)) {
                long s0 = sinceObj.optLong("bookmarks", 0L);
                JSONArray rows = sBookmarks(db, s0);
                out.put("bookmarks", rows);
                maxRev.put("bookmarks", maxRevOf(rows, s0));
            }
            /* 删除也只是一条「变化」：墓碑按类别水位过滤后随包带走，
               接收端按自己的拉取方式决定要不要执行。 */
            long tombFloor = Long.MAX_VALUE;
            boolean anyCat = false;
            for (String k : new String[]{"timeline", "starred", "clipboard", "snippets",
                    "vault", "notifications", "bookmarks"}) {
                if (!allowed.optBoolean(k, false)) continue;
                anyCat = true;
                tombFloor = Math.min(tombFloor, sinceObj.optLong(k, 0L));
            }
            JSONArray tomb = new JSONArray();
            if (anyCat) {
                Cursor cur = null;
                try {
                    cur = db.rawQuery("SELECT tbl,uid,ck,rev FROM tombstones WHERE rev>?"
                                    + " ORDER BY rev ASC LIMIT 4000",
                            new String[]{String.valueOf(tombFloor == Long.MAX_VALUE ? 0L : tombFloor)});
                    while (cur.moveToNext()) {
                        String tbl = str(cur, 0);
                        String cat = catOfTable(tbl);
                        boolean ok = "timeline".equals(cat) ? (tl || st) : allowed.optBoolean(cat, false);
                        if (!ok) continue;
                        long r = cur.getLong(3);
                        tomb.put(new JSONObject().put("t", tbl).put("u", str(cur, 1))
                                .put("k", str(cur, 2)).put("r", r));
                        if (maxRev.has(cat)) maxRev.put(cat, Math.max(maxRev.optLong(cat, 0L), r));
                    }
                } catch (Exception e) { Log.w(TAG, "tomb: " + e); }
                finally { if (cur != null) cur.close(); }
            }
            out.put("tomb", tomb);
            out.put("maxRev", maxRev);
        } catch (Exception e) { Log.w(TAG, "syncDelta: " + e); }
        return out;
    }

    /** 接收端按行写入：先按 uid 认，再按内容指纹认，最后才新建。
     *  认出来就更新为对端身份，之后这条记录在两台设备上就有了同一个 uid，
     *  编辑与删除才能真正跟着走。 */
    private long[] findSyncRow(SQLiteDatabase db, String tbl, String uid, String ck) {
        Cursor c = null;
        try {
            if (uid != null && !uid.isEmpty()) {
                c = db.rawQuery("SELECT _id,rev FROM " + tbl + " WHERE uid=? LIMIT 1",
                        new String[]{uid});
                if (c.moveToFirst()) return new long[]{c.getLong(0), c.getLong(1)};
                c.close(); c = null;
            }
            if (ck != null && !ck.isEmpty()) {
                c = db.rawQuery("SELECT _id,rev FROM " + tbl + " WHERE ck=? LIMIT 1",
                        new String[]{ck});
                if (c.moveToFirst()) return new long[]{c.getLong(0), c.getLong(1)};
            }
        } catch (Exception ignored) { }
        finally { if (c != null) c.close(); }
        return null;
    }

    private long tombRevOf(SQLiteDatabase db, String tbl, String uid, String ck) {
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT COALESCE(MAX(rev),0) FROM tombstones WHERE tbl=?"
                            + " AND (ck=? OR (uid<>'' AND uid=?))",
                    new String[]{tbl, ck == null ? "" : ck, uid == null ? "" : uid});
            if (c.moveToFirst()) return c.getLong(0);
        } catch (Exception ignored) { }
        finally { if (c != null) c.close(); }
        return 0L;
    }

    private ContentValues rowValues(String tbl, JSONObject x, String src) {
        ContentValues v = new ContentValues();
        switch (tbl) {
            case "events": {
                String app = x.optString("app", "notes");
                v.put("package", app);
                v.put("app_name", AppCatalog.label(appCtx, app));
                v.put("timestamp", x.optLong("ts", System.currentTimeMillis()));
                v.put("text", x.optString("text", ""));
                v.put("duration", x.optInt("duration", 0));
                v.put("starred", x.optBoolean("starred", false) ? 1 : 0);
                v.put("tags", x.optJSONArray("tags") == null ? "" : x.optJSONArray("tags").toString());
                v.put("note", x.optString("note", ""));
                v.put("source", SOURCE_IMPORTED);
                break;
            }
            case "clips":
                v.put("text", x.optString("text", ""));
                v.put("timestamp", x.optLong("ts", System.currentTimeMillis()));
                v.put("pinned", x.optBoolean("pinned", false) ? 1 : 0);
                v.put("grp", x.optString("group", ""));
                break;
            case "snippets": {
                long ts = x.optLong("ts", System.currentTimeMillis());
                v.put("text", x.optString("text", ""));
                v.put("grp", x.optString("group", ""));
                v.put("timestamp", ts);
                v.put("sort_order", x.optInt("order", (int) -ts));
                v.put("tags", x.optJSONArray("tags") == null ? "[]" : x.optJSONArray("tags").toString());
                break;
            }
            case "vault":
                v.put("name", x.optString("name", ""));
                v.put("account", x.optString("account", ""));
                try { v.put("secret", Crypto.encryptVault(appCtx, x.optString("secret", ""))); }
                catch (Exception e) { v.put("secret", ""); }
                v.put("note", x.optString("note", ""));
                v.put("tags", x.optJSONArray("tags") == null ? "" : x.optJSONArray("tags").toString());
                try {
                    v.put("extra", encodeFields(appCtx, cleanFields(x.optJSONArray("fields"))));
                } catch (Exception e) { v.put("extra", ""); }
                v.put("favorite", x.optBoolean("favorite", false) ? 1 : 0);
                v.put("timestamp", x.optLong("ts", System.currentTimeMillis()));
                v.put("icon", x.optString("icon", ""));
                v.put("app", x.optString("app", ""));
                v.put("apppkg", x.optString("apppkg", ""));
                v.put("url", x.optString("url", ""));
                v.put("browser", x.optBoolean("browser", false) ? 1 : 0);
                break;
            case "notifications": {
                String pkg = x.optString("pkg", "");
                if (pkg.isEmpty()) pkg = x.optString("app", "");
                v.put("package", pkg);
                v.put("title", x.optString("title", ""));
                v.put("text", x.optString("text", ""));
                v.put("category", x.optString("category", "other"));
                v.put("timestamp", x.optLong("ts", System.currentTimeMillis()));
                v.put("is_read", x.optBoolean("read", false) ? 1 : 0);
                break;
            }
            case "bookmarks": {
                String url = x.optString("url", "").trim();
                String title = x.optString("title", "");
                v.put("title", title.isEmpty() ? url : title);
                v.put("url", url);
                v.put("folder", normFolder(x.optString("folder", "")));
                v.put("tags", x.optJSONArray("tags") == null ? "[]" : x.optJSONArray("tags").toString());
                v.put("summary", x.optString("summary", ""));
                long ts = x.optLong("ts", 0L);
                if (ts <= 0) ts = System.currentTimeMillis();
                v.put("timestamp", ts);
                v.put("created_at", x.optLong("createdAt", ts));
                v.put("is_read", x.optBoolean("read", false) ? 1 : 0);
                v.put("favicon", x.optString("favicon", ""));
                v.put("snapshot", x.optString("snapshot", ""));
                break;
            }
            default: break;
        }
        v.put("src", effSrc(x, src));
        v.put("uid", x.optString("uid", ""));
        v.put("rev", x.optLong("rev", 0L));
        v.put("ck", x.optString("ck", ""));
        return v;
    }

    private int applyRows(SQLiteDatabase db, String tbl, JSONArray rows, String src) {
        if (rows == null) return 0;
        int changed = 0;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject x = rows.optJSONObject(i);
            if (x == null) continue;
            String uid = x.optString("uid", ""), ck = x.optString("ck", "");
            long rev = x.optLong("rev", 0L);
            String text = x.optString("text", "");
            if ("events".equals(tbl) && text.isEmpty()) continue;
            if ("clips".equals(tbl) && text.isEmpty()) continue;
            if ("bookmarks".equals(tbl) && x.optString("url", "").trim().isEmpty()) continue;
            long[] hit = findSyncRow(db, tbl, uid, ck);
            try {
                if (hit != null) {
                    if (rev > hit[1]) {
                        if (db.update(tbl, rowValues(tbl, x, src), "_id=?",
                                new String[]{String.valueOf(hit[0])}) > 0) changed++;
                        if ("events".equals(tbl)) writeVersions(db, hit[0], x);
                    } else if (!uid.isEmpty()) {
                        /* 同一条内容但还没有共同身份：认领对端 uid，之后编辑/删除能对上 */
                        ContentValues idv = new ContentValues();
                        idv.put("uid", uid);
                        db.update(tbl, idv, "_id=?", new String[]{String.valueOf(hit[0])});
                    }
                    continue;
                }
                /* 已经删掉的记录不能被旧回包复活 */
                if (tombRevOf(db, tbl, uid, ck) >= rev) continue;
                long id = db.insert(tbl, null, rowValues(tbl, x, src));
                if (id < 0) continue;
                changed++;
                if ("events".equals(tbl)) writeVersions(db, id, x);
                if ("bookmarks".equals(tbl)) {
                    String f = normFolder(x.optString("folder", ""));
                    if (!f.isEmpty()) addFolder(f);
                }
            } catch (Throwable t) { Log.w(TAG, "applyRows " + tbl + ": " + t); }
        }
        return changed;
    }

    private void writeVersions(SQLiteDatabase db, long eventId, JSONObject x) {
        try {
            db.delete("inputs", "event_id=?", new String[]{String.valueOf(eventId)});
            JSONArray vs = x.optJSONArray("versions");
            long ts = x.optLong("ts", System.currentTimeMillis());
            int n = vs == null ? 0 : vs.length();
            for (int i = 0; i < n; i++) {
                ContentValues in = new ContentValues();
                in.put("event_id", eventId);
                in.put("sequence", i);
                in.put("timestamp", ts - Math.max(0, n - 1 - i) * 200L);
                in.put("text", vs.optString(i, ""));
                db.insert("inputs", null, in);
            }
            if (n == 0) {
                ContentValues in = new ContentValues();
                in.put("event_id", eventId);
                in.put("sequence", 0);
                in.put("timestamp", ts);
                in.put("text", x.optString("text", ""));
                db.insert("inputs", null, in);
            }
        } catch (Throwable ignored) { }
    }

    /**
     * 应用增量包。返回实际变动行数。
     *
     * @param delOk 每个类别是否允许执行删除信号（由本机该项目的「拉取方式」决定）
     */
    public synchronized int applySyncV2(Context c, JSONObject root, JSONObject allowed,
                                        JSONObject delOk, String src) {
        SQLiteDatabase db = getWritableDatabase();
        int changed = 0;
        try {
            if (allowed.optBoolean("timeline", false) || allowed.optBoolean("starred", false)) {
                JSONArray recs = root.optJSONArray("records");
                if (recs != null) {
                    JSONArray pick = new JSONArray();
                    boolean tl = allowed.optBoolean("timeline", false);
                    boolean st = allowed.optBoolean("starred", false);
                    for (int i = 0; i < recs.length(); i++) {
                        JSONObject x = recs.optJSONObject(i);
                        if (x == null) continue;
                        boolean star = x.optBoolean("starred", false);
                        if ((star && st) || (!star && tl)) pick.put(x);
                    }
                    changed += applyRows(db, "events", pick, src);
                }
            }
            if (allowed.optBoolean("clipboard", false))
                changed += applyRows(db, "clips", root.optJSONArray("clips"), src);
            if (allowed.optBoolean("snippets", false))
                changed += applyRows(db, "snippets", root.optJSONArray("snippets"), src);
            if (allowed.optBoolean("vault", false))
                changed += applyRows(db, "vault", root.optJSONArray("vault"), src);
            if (allowed.optBoolean("notifications", false))
                changed += applyRows(db, "notifications", root.optJSONArray("notifications"), src);
            if (allowed.optBoolean("bookmarks", false))
                changed += applyRows(db, "bookmarks", root.optJSONArray("bookmarks"), src);

            JSONArray tomb = root.optJSONArray("tomb");
            if (tomb != null) for (int i = 0; i < tomb.length(); i++) {
                JSONObject t = tomb.optJSONObject(i);
                if (t == null) continue;
                String tbl = t.optString("t", "");
                String cat = catOfTable(tbl);
                boolean on = "timeline".equals(cat)
                        ? (allowed.optBoolean("timeline", false) || allowed.optBoolean("starred", false))
                        : allowed.optBoolean(cat, false);
                if (!on || !delOk.optBoolean(cat, false)) continue;
                String uid = t.optString("u", ""), ck = t.optString("k", "");
                long rev = t.optLong("r", 0L);
                int n = 0;
                Cursor q = null;
                try {
                    q = db.rawQuery("SELECT _id,rev FROM " + tbl + " WHERE uid=? OR (ck<>'' AND ck=?)",
                            new String[]{uid, ck});
                    List<Long> kill = new ArrayList<>();
                    while (q.moveToNext()) {
                        if (q.getLong(1) <= rev) kill.add(q.getLong(0));
                    }
                    q.close(); q = null;
                    for (long id : kill)
                        n += db.delete(tbl, "_id=?", new String[]{String.valueOf(id)});
                    if (!kill.isEmpty() && "events".equals(tbl))
                        db.delete("inputs", "event_id NOT IN (SELECT _id FROM events)", null);
                } catch (Throwable ignored) { }
                finally { if (q != null) q.close(); }
                changed += n;
                /* 删掉的这条要在本地留墓碑，否则下次自己推包会把对端删掉的又推回去 */
                try {
                    ContentValues tv = new ContentValues();
                    tv.put("tbl", tbl); tv.put("uid", uid); tv.put("ck", ck);
                    tv.put("rev", rev); tv.put("ts", System.currentTimeMillis() / 1000);
                    db.insertWithOnConflict("tombstones", null, tv,
                            SQLiteDatabase.CONFLICT_REPLACE);
                } catch (Throwable ignored) { }
            }
            try { db.delete("tombstones", "ts<?", new String[]{String.valueOf(
                    System.currentTimeMillis() / 1000 - 45L * 86400L)}); } catch (Throwable ignored) { }
        } catch (Throwable t) { Log.w(TAG, "applySyncV2: " + t); }
        return changed;
    }

    /** 文件夹清单（含空文件夹），按路径排序。 */
    public JSONArray readFolders() {
        JSONArray a = new JSONArray(); Cursor cur = null;
        try {
            cur = getReadableDatabase().rawQuery(
                    "SELECT path FROM folders ORDER BY path COLLATE NOCASE", null);
            while (cur != null && cur.moveToNext()) a.put(str(cur, 0));
        } catch (Throwable t) { Log.w(TAG, "folders: " + t); }
        finally { if (cur != null) cur.close(); }
        return a;
    }

    /** 新建文件夹：父级路径逐段补进表里，保证树能展开。 */
    public synchronized boolean addFolder(String path) {
        String p = normFolder(path);
        if (p.isEmpty()) return false;
        SQLiteDatabase db = getWritableDatabase();
        String[] seg = p.split("/");
        StringBuilder acc = new StringBuilder();
        for (String s : seg) {
            if (s.trim().isEmpty()) continue;
            if (acc.length() > 0) acc.append('/');
            acc.append(s.trim());
            ContentValues v = new ContentValues();
            v.put("path", acc.toString());
            v.put("created_at", System.currentTimeMillis());
            try { db.insertWithOnConflict("folders", null, v, SQLiteDatabase.CONFLICT_IGNORE); }
            catch (Throwable ignored) { }
        }
        return true;
    }

    public synchronized int deleteFolder(String path) {
        String p = normFolder(path);
        if (p.isEmpty()) return 0;
        SQLiteDatabase db = getWritableDatabase();
        /* 删除文件夹连同它的子文件夹与其中的书签一起删（用户明确要求级联）。
           返回值 = 删掉的书签条数，供前端提示。 */
        int deleted = db.delete("bookmarks", "folder=? OR folder LIKE ?", new String[]{p, p + "/%"});
        db.delete("folders", "path=? OR path LIKE ?", new String[]{p, p + "/%"});
        return deleted;
    }

    public synchronized int renameFolder(String from, String to) {
        String a = normFolder(from), b = normFolder(to);
        if (a.isEmpty() || b.isEmpty() || a.equals(b)) return 0;
        addFolder(b);
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("UPDATE bookmarks SET folder = ? || substr(folder, ?) WHERE folder = ? OR folder LIKE ?",
                new Object[]{b, a.length() + 1, a, a + "/%"});
        Cursor cur = null;
        java.util.List<String> olds = new java.util.ArrayList<>();
        try {
            cur = db.rawQuery("SELECT path FROM folders WHERE path=? OR path LIKE ?",
                    new String[]{a, a + "/%"});
            while (cur != null && cur.moveToNext()) olds.add(str(cur, 0));
        } catch (Throwable ignored) {
        } finally { if (cur != null) cur.close(); }
        for (String o : olds) {
            ContentValues v = new ContentValues();
            v.put("path", b + o.substring(a.length()));
            try { db.insertWithOnConflict("folders", null, v, SQLiteDatabase.CONFLICT_IGNORE); }
            catch (Throwable ignored) { }
        }
        db.delete("folders", "path=? OR path LIKE ?", new String[]{a, a + "/%"});
        return olds.size();
    }

    static String normFolder(String p) {
        if (p == null) return "";
        String s = p.replace('\\', '/').trim();
        while (s.startsWith("/")) s = s.substring(1);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s.replaceAll("/{2,}", "/");
    }

    public synchronized long addBookmark(JSONObject o) {
        try {
            ContentValues v = new ContentValues();
            v.put("title", o.optString("title", "").isEmpty() ? o.optString("url", "") : o.optString("title", ""));
            v.put("url", o.optString("url", ""));
            v.put("folder", normFolder(o.optString("folder", "")));
            JSONArray t = o.optJSONArray("tags");
            v.put("tags", t == null ? "[]" : t.toString());
            v.put("summary", o.optString("summary", ""));
            v.put("timestamp", System.currentTimeMillis());
            v.put("created_at", System.currentTimeMillis());
            v.put("src", o.optString("src", ""));
            v.put("favicon", o.optString("favicon", ""));
            long id = getWritableDatabase().insert("bookmarks", null, v);
            String f = v.getAsString("folder");
            if (f != null && !f.isEmpty()) addFolder(f);
            return id;
        } catch (Throwable t) { return -1; }
    }

    /** 把离线快照路径写回书签。 */
    public synchronized boolean setSnapshot(long id, String path) {
        try {
            ContentValues v = new ContentValues();
            v.put("snapshot", path == null ? "" : path);
            return getWritableDatabase().update("bookmarks", v, "_id=?",
                    new String[]{String.valueOf(id)}) > 0;
        } catch (Throwable t) { return false; }
    }

    public synchronized String snapshotPath(long id) {
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery("SELECT snapshot FROM bookmarks WHERE _id=?",
                    new String[]{String.valueOf(id)});
            if (c != null && c.moveToFirst()) return str(c, 0);
        } catch (Throwable ignored) {
        } finally { if (c != null) c.close(); }
        return "";
    }

    public synchronized void updateBookmark(long id, JSONObject o) {
        try {
            ContentValues v = new ContentValues();
            if (o.has("title")) v.put("title", o.optString("title", ""));
            if (o.has("url")) v.put("url", o.optString("url", ""));
            if (o.has("folder")) v.put("folder", normFolder(o.optString("folder", "")));
            if (o.has("tags")) {
                JSONArray t = o.optJSONArray("tags");
                v.put("tags", t == null ? "[]" : t.toString());
            }
            if (o.has("summary")) v.put("summary", o.optString("summary", ""));
            if (o.has("favicon")) v.put("favicon", o.optString("favicon", ""));
            if (o.has("read")) v.put("is_read", o.optBoolean("read", false) ? 1 : 0);
            if (v.size() == 0) return;
            getWritableDatabase().update("bookmarks", v, "_id=?", new String[]{String.valueOf(id)});
            if (o.has("folder")) {
                String f = normFolder(o.optString("folder", ""));
                if (!f.isEmpty()) addFolder(f);
            }
        } catch (Throwable ignored) { }
    }

    /**
     * 标签整体改名 / 删除。书签的 tags 是 JSON 数组文本，SQL 改不动，
     * 所以先扫出命中的行，改完再逐条写回。改名撞上已有标签时合并成一条，
     * 不会在同一条书签里留下两个同名标签。
     * @param to 为空表示删除该标签
     * @return 实际改动的书签条数
     */
    public synchronized int retagBookmarks(String from, String to) {
        if (from == null) return 0;
        from = from.trim();
        String dst = to == null ? "" : to.trim();
        if (from.isEmpty() || from.equals(dst)) return 0;
        java.util.LinkedHashMap<Long, String> hits = new java.util.LinkedHashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "select _id,tags from bookmarks where tags like ?", new String[]{"%" + from + "%"})) {
            while (c.moveToNext()) hits.put(c.getLong(0), c.getString(1));
        } catch (Throwable ignored) { return 0; }
        int n = 0;
        for (java.util.Map.Entry<Long, String> e : hits.entrySet()) {
            String nt = retagIn(e.getValue(), from, dst);
            if (nt == null) continue;
            ContentValues v = new ContentValues();
            v.put("tags", nt);
            try {
                n += getWritableDatabase().update("bookmarks", v, "_id=?",
                        new String[]{String.valueOf(e.getKey())});
            } catch (Throwable ignored) { }
        }
        return n;
    }

    /** 某条书签的 tags JSON 里有没有这个标签（改名时用来判断是「合并」还是「重命名」）。 */
    public synchronized boolean hasBookmarkTag(String tag) {
        if (tag == null || tag.trim().isEmpty()) return false;
        String t = tag.trim();
        try (Cursor c = getReadableDatabase().rawQuery(
                "select tags from bookmarks where tags like ?", new String[]{"%" + t + "%"})) {
            while (c.moveToNext()) {
                JSONArray a = new JSONArray(c.getString(0) == null ? "[]" : c.getString(0));
                for (int i = 0; i < a.length(); i++) if (t.equals(a.optString(i, ""))) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** dst 为空 = 删掉 from；否则把 from 换成 dst 并去重。没命中返回 null。 */
    private static String retagIn(String json, String from, String dst) {
        try {
            JSONArray a = new JSONArray(json == null || json.isEmpty() ? "[]" : json);
            JSONArray out = new JSONArray();
            boolean hit = false;
            for (int i = 0; i < a.length(); i++) {
                String t = a.optString(i, "");
                if (t.equals(from)) { hit = true; t = dst; }
                if (t.isEmpty()) continue;
                boolean dup = false;
                for (int j = 0; j < out.length(); j++) if (t.equals(out.optString(j, ""))) { dup = true; break; }
                if (!dup) out.put(t);
            }
            return hit ? out.toString() : null;
        } catch (Throwable t) { return null; }
    }

    /** 批量标记已读 / 未读。 */
    public synchronized int markBookmarks(JSONArray ids, boolean read) {
        if (ids == null || ids.length() == 0) return 0;
        ContentValues v = new ContentValues();
        v.put("is_read", read ? 1 : 0);
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < ids.length(); i++) {
            long id = num("b", ids.optString(i, ""));
            if (id <= 0) continue;
            if (in.length() > 0) in.append(',');
            in.append(id);
        }
        if (in.length() == 0) return 0;
        return getWritableDatabase().update("bookmarks", v, "_id IN (" + in + ")", null);
    }

    public synchronized int deleteBookmarks(JSONArray ids) {
        if (ids == null) return 0;
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < ids.length(); i++) {
            long id = num("b", ids.optString(i, ""));
            if (id <= 0) continue;
            if (in.length() > 0) in.append(',');
            in.append(id);
        }
        if (in.length() == 0) return 0;
        return getWritableDatabase().delete("bookmarks", "_id IN (" + in + ")", null);
    }

    public synchronized int moveBookmarks(JSONArray ids, String folder) {
        if (ids == null || ids.length() == 0) return 0;
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < ids.length(); i++) {
            long id = num("b", ids.optString(i, ""));
            if (id <= 0) continue;
            if (in.length() > 0) in.append(',');
            in.append(id);
        }
        if (in.length() == 0) return 0;
        ContentValues v = new ContentValues();
        v.put("folder", normFolder(folder == null ? "" : folder));
        int n = getWritableDatabase().update("bookmarks", v, "_id IN (" + in + ")", null);
        if (n > 0) addFolder(folder);
        return n;
    }

    /** 单条书签的 {标题, 网址, 已有摘要}；给 AI 生成时判断是否跳过。 */
    public synchronized JSONArray bookmarkById(long id) {
        JSONArray out = new JSONArray();
        Cursor cur = null;
        try {
            cur = getReadableDatabase().rawQuery(
                    "SELECT title,url,summary FROM bookmarks WHERE _id=?",
                    new String[]{String.valueOf(id)});
            if (cur != null && cur.moveToFirst()) {
                out.put(str(cur, 0)); out.put(str(cur, 1)); out.put(str(cur, 2));
            }
        } catch (Throwable t) { Log.w(TAG, "bookmarkById: " + t); }
        finally { if (cur != null) cur.close(); }
        return out;
    }

    private static long num(String prefix, String id) {        if (id == null) return 0;
        String x = id.startsWith(prefix) ? id.substring(prefix.length()) : id;
        try { return Long.parseLong(x.trim()); } catch (Throwable t) { return 0; }
    }

    /** 导入浏览器导出的 Netscape 书签 HTML（文件夹层级折算成 "a/b"）。 */
    public synchronized int importBookmarksHtml(String html) {
        if (html == null || html.isEmpty()) return 0;
        int n = 0;
        /* 逐行扫描：<DL> 进一层，</DL> 出一层，<H3> 记当前层名称 */
        String[] lines = html.split("(?i)(?=<DT>|</DL>|<DL>)");
        java.util.ArrayDeque<String> stack = new java.util.ArrayDeque<>();
        String pending = null;
        for (String raw : lines) {
            String line = raw.trim();
            String low = line.toLowerCase(java.util.Locale.ROOT);
            if (low.startsWith("</dl")) { if (!stack.isEmpty()) stack.pop(); continue; }
            if (low.startsWith("<dl")) { stack.push(pending == null ? "" : pending); pending = null; continue; }
            java.util.regex.Matcher h = java.util.regex.Pattern
                    .compile("(?is)<h3[^>]*>(.*?)</h3>").matcher(line);
            if (h.find()) { pending = stripTags(h.group(1)); continue; }
            java.util.regex.Matcher a = java.util.regex.Pattern
                    .compile("(?is)<a\\s[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>").matcher(line);
            if (a.find()) {
                String url = a.group(1).trim();
                String title = stripTags(a.group(2));
                if (url.isEmpty() || url.toLowerCase(java.util.Locale.ROOT).startsWith("javascript:")) continue;
                StringBuilder folder = new StringBuilder();
                java.util.Iterator<String> it = stack.descendingIterator();
                while (it.hasNext()) {
                    String seg = it.next();
                    if (seg == null || seg.isEmpty()) continue;
                    if (folder.length() > 0) folder.append('/');
                    folder.append(seg);
                }
                ContentValues v = new ContentValues();
                v.put("title", title.isEmpty() ? url : title);
                v.put("url", url);
                v.put("folder", folder.toString());
                v.put("tags", "[]");
                v.put("summary", "");
                v.put("timestamp", System.currentTimeMillis());
                v.put("src", "import");
                try { if (getWritableDatabase().insert("bookmarks", null, v) > 0) n++; }
                catch (Throwable ignored) { }
            }
        }
        if (n == 0) {
            /* 兜底：结构不规范时只抽 <a href> */
            java.util.regex.Matcher a = java.util.regex.Pattern
                    .compile("(?is)<a\\s[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>").matcher(html);
            while (a.find()) {
                String url = a.group(1).trim();
                if (url.isEmpty()) continue;
                ContentValues v = new ContentValues();
                v.put("title", stripTags(a.group(2)).isEmpty() ? url : stripTags(a.group(2)));
                v.put("url", url);
                v.put("folder", "");
                v.put("tags", "[]");
                v.put("summary", "");
                v.put("timestamp", System.currentTimeMillis());
                v.put("src", "import");
                try { if (getWritableDatabase().insert("bookmarks", null, v) > 0) n++; }
                catch (Throwable ignored) { }
            }
        }
        return n;
    }

    private static String stripTags(String s) {
        if (s == null) return "";
        String x = s.replaceAll("(?is)<[^>]+>", "");
        x = x.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
             .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ");
        return x.trim();
    }

    /** 导出 Netscape 书签 HTML，可直接被 Chrome / Edge / Firefox 导入。 */
    public synchronized String exportBookmarksHtml() {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
          .append("<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n");
        Cursor cur = null;
        java.util.LinkedHashMap<String, java.util.List<String[]>> groups = new java.util.LinkedHashMap<>();
        try {
            cur = getReadableDatabase().rawQuery(
                    "SELECT title,url,folder FROM bookmarks ORDER BY folder COLLATE NOCASE, sort_order, timestamp DESC", null);
            while (cur.moveToNext()) {
                String folder = str(cur, 2);
                groups.computeIfAbsent(folder, k -> new java.util.ArrayList<>())
                        .add(new String[]{str(cur, 0), str(cur, 1)});
            }
        } catch (Throwable e) { Log.w(TAG, "exportBookmarks: " + e); }
        finally { if (cur != null) cur.close(); }
        for (java.util.Map.Entry<String, java.util.List<String[]>> e : groups.entrySet()) {
            String folder = e.getKey();
            if (folder != null && !folder.isEmpty()) {
                sb.append("    <DT><H3>").append(escHtml(folder)).append("</H3>\n    <DL><p>\n");
            }
            for (String[] it : e.getValue())
                sb.append("        <DT><A HREF=\"").append(escHtml(it[1])).append("\">")
                  .append(escHtml(it[0])).append("</A>\n");
            if (folder != null && !folder.isEmpty()) sb.append("    </DL><p>\n");
        }
        sb.append("</DL><p>\n");
        return sb.toString();
    }

    private static String escHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private JSONArray readNotifications(SQLiteDatabase db, Context ctx, Set<String> pkgs) {
        JSONArray a = new JSONArray(); Cursor c = null;
        try {
            c = db.rawQuery("SELECT _id,package,title,text,category,timestamp,is_read,src "
                    + "FROM notifications ORDER BY timestamp DESC LIMIT 20000", null);
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                String pkg = str(c, 1);
                if (pkgs != null && !pkg.isEmpty()) pkgs.add(pkg);
                o.put("id", "n" + c.getLong(0)); o.put("app", AppCatalog.idFor(pkg));
                o.put("pkg", pkg);
                o.put("icon", AppCatalog.icon(ctx, pkg));
                o.put("title", str(c, 2)); o.put("text", str(c, 3));
                o.put("category", str(c, 4)); o.put("ts", c.getLong(5));
                o.put("read", c.getInt(6) == 1); o.put("src", str(c, 7));
                a.put(o);
            }
        } catch (Exception e) { Log.w(TAG, "notifications: " + e); }
        finally { if (c != null) c.close(); }
        return a;
    }

    /** 网页管理的「通知」面板只取最近 N 条，不必把两万条全塞进 JSON。 */
    public synchronized JSONArray recentNotifications(Context c, int limit) {
        JSONArray a = new JSONArray();
        Cursor cur = null;
        try {
            cur = getReadableDatabase().rawQuery(
                    "SELECT _id,package,title,text,category,timestamp,is_read FROM notifications "
                            + "ORDER BY timestamp DESC LIMIT " + Math.max(1, Math.min(limit, 200)), null);
            while (cur.moveToNext()) {
                String pkg = str(cur, 1);
                a.put(new JSONObject().put("id", cur.getLong(0)).put("pkg", pkg)
                        .put("app", AppCatalog.label(c, pkg))
                        .put("title", str(cur, 2)).put("text", str(cur, 3))
                        .put("cat", str(cur, 4)).put("ts", cur.getLong(5))
                        .put("read", cur.getInt(6) == 1));
            }
        } catch (Throwable t) { Log.w(TAG, "recentNotifications: " + t); }
        finally { if (cur != null) cur.close(); }
        return a;
    }

    public synchronized String payload(Context c) {
        JSONObject root = new JSONObject();
        try {
            SQLiteDatabase db = getReadableDatabase();
            List<Long> ids = new ArrayList<>();
            Set<String> packages = new LinkedHashSet<>();
            root.put("records", readEvents(db, ids, packages));
            root.put("clips", readClips(db));
            root.put("snippets", readSnippets(db));
            root.put("vault", readVault(db, false, c));
            root.put("notifications", readNotifications(db, c, packages));
            root.put("bookmarks", readBookmarks(db));
            root.put("folders", readFolders());
            /* 忽略规则、白名单与手动登记的应用必须常驻应用管理列表。
               旧实现只从记录里聚合包名，删光某应用的历史记录后该应用会
               从列表消失，导致无法再取消忽略。 */
            JSONArray managed = Prefs.managedApps(c);
            for (int mi = 0; mi < managed.length(); mi++) {
                String mp = managed.optString(mi, "");
                if (!mp.isEmpty()) packages.add(mp);
            }
            for (String ig : Prefs.ignoredApps()) packages.add(ig);
            for (String wl : Prefs.whitelist()) packages.add(wl);
            root.put("apps", AppCatalog.metas(c, packages));
            JSONObject st = new JSONObject();
            st.put("service", StenographerService.isEnabled(c));
            st.put("notifyPermission", NotifyListener.isEnabled(c));
            st.put("native", NativeDiff.available());
            st.put("dbCount", count());
            st.put("dbSize", sizeLabel(c));
            /* 设置页「清除缓存」显示真实缓存体积（cacheDir + 外部 cacheDir）。 */
            long cacheBytes = Caches.size(c);
            st.put("cacheBytes", cacheBytes);
            st.put("cacheSize", Caches.label(cacheBytes));
            st.put("pin", Prefs.hasPin(c));
            st.put("pinBackupReady", Prefs.pinBackupReady(c));
            st.put("biometric", Prefs.biometric());
            st.put("notifyBlacklist", Prefs.notifyBlacklistJson(c));
            /* 版本号取真实 versionName（dev / release），不再写死 release。 */
            String verName = "1.0.0";
            try {
                verName = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            } catch (Throwable ignored) { }
            st.put("version", verName == null || verName.isEmpty() ? "1.0.0" : verName);
            st.put("vaultDefaults", Prefs.vaultDefaults(c));
            /* 浏览器列表必须随 payload 下发。之前只写在 Bridge.status() 里，
               网页层 reload() 读的是 payload.status，所以保存成功但列表一直显示 0 个。 */
            st.put("sdk", android.os.Build.VERSION.SDK_INT);
            st.put("serviceAlive", StenographerService.serviceAlive());
            st.put("postNotif", NotifRestore.canPost(c));
            root.put("status", st);
        } catch (Exception e) { Log.w(TAG, "payload: " + e); }
        return root.toString();
    }

    private String sizeLabel(Context c) {
        try {
            File f = c.getDatabasePath(DB);
            long n = f.exists() ? f.length() : 0L;
            return n < 1024 * 1024 ? (Math.max(1, n / 1024) + " KB") : (n / 1024 / 1024 + " MB");
        } catch (Exception e) { return "本机"; }
    }

    /** Full plaintext payload for an encrypted backup (never written unencrypted to disk). */
    public synchronized String backupPayload(Context c) {
        JSONObject root = new JSONObject();
        try {
            SQLiteDatabase db = getReadableDatabase();
            root.put("kind", "rewind-backup");
            root.put("version", 1);
            root.put("created", System.currentTimeMillis());
            root.put("records", readEvents(db, new ArrayList<Long>(), new LinkedHashSet<String>()));
            root.put("clips", readClips(db));
            root.put("snippets", readSnippets(db));
            root.put("vault", readVault(db, true, c));
            root.put("notifications", readNotifications(db, c, null));
            root.put("bookmarks", readBookmarks(db));
            root.put("folders", readFolders());
            /* 藏影阁只存文件引用（URI / 路径），备份必须带上，否则换机后「引用的内容全丢」。
               这里保存的是引用清单，不复制图片/视频本体。 */
            root.put("gallery", new JSONArray(Prefs.galleryRaw(c)));
            root.put("settings", Prefs.settings());
        } catch (Exception e) { Log.w(TAG, "backupPayload: " + e); }
        return root.toString();
    }

    /** Merges a decrypted backup into the local database. Returns inserted row count. */
    public synchronized int importBackup(Context c, JSONObject root) throws Exception {
        int added = 0;
        JSONArray recs = root.optJSONArray("records");
        if (recs != null) for (int i = 0; i < recs.length(); i++) {
            JSONObject x = recs.optJSONObject(i); if (x == null) continue;
            String text = x.optString("text", ""); if (text.isEmpty()) continue;
            JSONArray vs = x.optJSONArray("versions");
            List<String> list = new ArrayList<>();
            if (vs != null) for (int j = 0; j < vs.length(); j++) list.add(vs.optString(j, ""));
            if (list.isEmpty()) list.add(text);
            long ts = x.optLong("ts", System.currentTimeMillis());
            long id = insert(c, x.optString("app", "notes"), list, ts - 1000L, ts, SOURCE_IMPORTED);
            if (id < 0) continue;
            if (x.optBoolean("starred")) setStar(id, true);
            if (x.optJSONArray("tags") != null) setTags(id, x.optJSONArray("tags"));
            if (!x.optString("note", "").isEmpty()) setNote(id, x.optString("note"));
            added++;
        }
        JSONArray clips = root.optJSONArray("clips");
        if (clips != null) for (int i = 0; i < clips.length(); i++) {
            JSONObject x = clips.optJSONObject(i); if (x == null) continue;
            long cid = addClip(x.optString("text", ""), x.optLong("ts", System.currentTimeMillis()));
            /* 备份里的分组要跟着恢复，否则换机后分组全丢。 */
            String grp = x.optString("group", "");
            if (cid > 0 && !grp.isEmpty()) setClipGroup(cid, grp);
            added++;
        }
        JSONArray snips = root.optJSONArray("snippets");
        if (snips != null) for (int i = 0; i < snips.length(); i++) {
            JSONObject x = snips.optJSONObject(i); if (x == null) continue;
            addSnippet(x.optString("text", ""), x.optString("group", "")); added++;
        }
        JSONArray vault = root.optJSONArray("vault");
        if (vault != null) for (int i = 0; i < vault.length(); i++) {
            JSONObject x = vault.optJSONObject(i); if (x == null) continue;
            addVault(c, x); added++;
        }
        JSONArray notes = root.optJSONArray("notifications");
        if (notes != null) for (int i = 0; i < notes.length(); i++) {
            JSONObject x = notes.optJSONObject(i); if (x == null) continue;
            addNotification(x.optString("app", ""), x.optString("title", ""),
                    x.optString("text", ""), x.optString("category", "other"),
                    x.optLong("ts", System.currentTimeMillis()));
            added++;
        }
        JSONArray bms = root.optJSONArray("bookmarks");
        if (bms != null) for (int i = 0; i < bms.length(); i++) {
            JSONObject x = bms.optJSONObject(i);
            if (x == null) continue;
            if (insertBookmarkRow(x, x.optString("src", "")) > 0) added++;
        }
        /* 恢复藏影阁引用。按 id 去重合并到本地清单，不覆盖本机已有的引用。 */
        JSONArray gal = root.optJSONArray("gallery");
        if (gal != null && gal.length() > 0) mergeGalleryRefs(c, gal);
        return added;
    }

    /** 把备份里的藏影阁引用并入本机清单（按 id / uri 去重，本地优先）。 */
    private void mergeGalleryRefs(Context c, JSONArray incoming) {
        try {
            JSONArray cur = new JSONArray(Prefs.galleryRaw(c));
            java.util.HashSet<String> seen = new java.util.HashSet<>();
            for (int i = 0; i < cur.length(); i++) {
                JSONObject o = cur.optJSONObject(i);
                if (o == null) continue;
                String k = o.optString("id", "");
                if (k.isEmpty()) k = o.optString("uri", "");
                if (!k.isEmpty()) seen.add(k);
            }
            int n = 0;
            for (int i = 0; i < incoming.length(); i++) {
                JSONObject o = incoming.optJSONObject(i);
                if (o == null) continue;
                String k = o.optString("id", "");
                if (k.isEmpty()) k = o.optString("uri", "");
                if (!k.isEmpty() && seen.contains(k)) continue;
                cur.put(o);
                if (!k.isEmpty()) seen.add(k);
                n++;
            }
            if (n > 0) Prefs.setGalleryRaw(c, cur.toString());
        } catch (Throwable ignored) { }
    }

    /**
     * Merge (without deleting) a decrypted LAN snapshot. Duplicates are dropped
     * by content key; when the same key exists on both sides the newer record
     * wins, which is the conflict rule for 双向同步.
     */
    public synchronized int importBackup(Context c, JSONObject root, boolean merge) throws Exception {
        if (!merge) return importBackup(c, root);
        SQLiteDatabase db = getWritableDatabase();
        JSONObject out = new JSONObject();
        out.put("records", mergeRecords(db, root.optJSONArray("records")));
        out.put("clips", mergeSimple(db, root.optJSONArray("clips"),
                "clips", "text=?", new String[]{"text"}));
        out.put("snippets", mergeSimple(db, root.optJSONArray("snippets"),
                "snippets", "text=?", new String[]{"text"}));
        out.put("vault", mergeSimple(db, root.optJSONArray("vault"),
                "vault", "name=? AND account=?", new String[]{"name", "account"}));
        out.put("notifications", mergeSimple(db, root.optJSONArray("notifications"),
                "notifications", "title=? AND text=? AND ABS(timestamp - ?) < 1000",
                new String[]{"title", "text", "ts"}));
        return importBackup(c, out);
    }

    /** 增量语义：剪切板 / 片段库 / 密码库按内容去重，只保留一条；
     *  内容相同但标签不同则把标签并入本地那一条；时光轴与通知笺由
     *  mergeRecords / 唯一时间戳规则各自保留。 */
    private JSONArray mergeSimple(SQLiteDatabase db, JSONArray src, String table,
                                  String where, String[] keys) {
        JSONArray out = new JSONArray();
        if (src == null) return out;
        boolean tagged = "snippets".equals(table) || "vault".equals(table);
        for (int i = 0; i < src.length(); i++) {
            JSONObject x = src.optJSONObject(i);
            if (x == null) continue;
            String[] args = new String[keys.length];
            for (int k = 0; k < keys.length; k++) args[k] = x.optString(keys[k], "");
            Cursor q = null;
            try {
                q = db.rawQuery("SELECT _id,timestamp FROM " + table + " WHERE " + where
                        + " LIMIT 1", args);
                if (q.moveToFirst()) {
                    long localId = q.getLong(0);
                    long localTs = q.getLong(1), remoteTs = x.optLong("ts", 0L);
                    q.close(); q = null;
                    if (tagged) {
                        /* 合并标签并保留较新的时间戳，不新增第二条记录 */
                        mergeTags(db, table, localId, x);
                        if (remoteTs > localTs) {
                            ContentValues cv = new ContentValues(); cv.put("timestamp", remoteTs);
                            db.update(table, cv, "_id=?", new String[]{String.valueOf(localId)});
                        }
                        continue;
                    }
                    if (remoteTs <= localTs) continue;
                    db.delete(table, where, args);   // 远端较新，替换本地旧行
                }
            } catch (Throwable ignored) { }
            finally { if (q != null) q.close(); }
            out.put(x);
        }
        return out;
    }

    private void mergeTags(SQLiteDatabase db, String table, long id, JSONObject remote) {
        try {
            String col = "snippets".equals(table) ? "tags" : "tags";
            Cursor c = db.rawQuery("SELECT " + col + " FROM " + table + " WHERE _id=?",
                    new String[]{String.valueOf(id)});
            JSONArray merged = new JSONArray();
            if (c != null) {
                if (c.moveToFirst()) {
                    String raw = str(c, 0);
                    if (!raw.isEmpty()) try { merged = new JSONArray(raw); } catch (Exception ignored) { }
                }
                c.close();
            }
            java.util.Set<String> set = new java.util.LinkedHashSet<>();
            for (int i = 0; i < merged.length(); i++) set.add(merged.optString(i, ""));
            String grp = remote.optString("group", "");
            if (!grp.isEmpty()) set.add(grp);
            JSONArray rt = remote.optJSONArray("tags");
            if (rt != null) for (int i = 0; i < rt.length(); i++) set.add(rt.optString(i, ""));
            JSONArray out = new JSONArray();
            for (String t : set) if (!t.isEmpty()) out.put(t);
            ContentValues cv = new ContentValues(); cv.put(col, out.toString());
            db.update(table, cv, "_id=?", new String[]{String.valueOf(id)});
        } catch (Throwable ignored) { }
    }
    /** 时光轴每条带 package + timestamp 等唯一属性：内容相同也各自保留，
     *  只在「同应用 + 同内容 + 同一秒」时才视为同一条。 */
    private JSONArray mergeRecords(SQLiteDatabase db, JSONArray src) {
        JSONArray out = new JSONArray();
        if (src == null) return out;
        for (int i = 0; i < src.length(); i++) {
            JSONObject x = src.optJSONObject(i);
            if (x == null) continue;
            String text = x.optString("text", "");
            if (text.isEmpty()) continue;
            Cursor q = null;
            try {
                q = db.rawQuery("SELECT timestamp FROM events WHERE text=? AND package=? "
                        + "AND ABS(timestamp - ?) < 1000 AND IFNULL(src,'')=? LIMIT 1",
                        new String[]{text, x.optString("app", ""),
                                String.valueOf(x.optLong("ts", 0L)), x.optString("src", "")});
                if (q.moveToFirst()) { q.close(); q = null; continue; }
            } catch (Throwable ignored) { }
            finally { if (q != null) q.close(); }
            out.put(x);
        }
        return out;
    }
    /** Applies a decrypted LAN snapshot.
     *  items   = categories enabled on this receiving side
     *  replace = categories that should be replaced wholesale (带删除 / 双向)
     *  Returns the number of rows actually changed, so the UI can show 变动数量. */
    public synchronized int applySync(Context c, JSONObject root, JSONObject items) {
        return applySync(c, root, items, new JSONObject(), "");
    }

    public synchronized int applySync(Context c, JSONObject root, JSONObject items,
                                      JSONObject replace) {
        return applySync(c, root, items, replace, "");
    }

    /** Applies a decrypted LAN snapshot and marks every newly inserted row with
     *  the remote device id, so the UI can show a coloured source dot. */
    public synchronized int applySync(Context c, JSONObject root, JSONObject items,
                                      JSONObject replace, String src) {
        SQLiteDatabase db = getWritableDatabase();
        boolean tl = items.optBoolean("timeline", false);
        boolean star = items.optBoolean("starred", false);
        boolean cl = items.optBoolean("clipboard", false);
        boolean sn = items.optBoolean("snippets", false);
        boolean va = items.optBoolean("vault", false);
        boolean no = items.optBoolean("notifications", false);
        boolean bk = items.optBoolean("bookmarks", false);
        boolean rtl = replace.optBoolean("timeline", false);
        boolean rstar = replace.optBoolean("starred", false);
        boolean rcl = replace.optBoolean("clipboard", false);
        boolean rsn = replace.optBoolean("snippets", false);
        boolean rva = replace.optBoolean("vault", false);
        boolean rno = replace.optBoolean("notifications", false);
        boolean rbk = replace.optBoolean("bookmarks", false);
        try {
            int deleted = 0;
            if (rtl) deleted += db.delete("events", "starred=0", null);
            if (rstar) deleted += db.delete("events", "starred=1", null);
            if (rtl || rstar) db.delete("inputs", "event_id NOT IN (SELECT _id FROM events)", null);
            if (rcl) deleted += db.delete("clips", null, null);
            if (rsn) deleted += db.delete("snippets", null, null);
            if (rva) deleted += db.delete("vault", null, null);
            if (rno) deleted += db.delete("notifications", null, null);
            if (rbk) deleted += db.delete("bookmarks", null, null);

            JSONObject sub = new JSONObject();
            JSONArray recs = root.optJSONArray("records");
            if (recs != null && (tl || star)) {
                JSONArray picked = new JSONArray();
                for (int i = 0; i < recs.length(); i++) {
                    JSONObject x = recs.optJSONObject(i);
                    if (x == null) continue;
                    boolean isStar = x.optBoolean("starred", false);
                    if ((isStar && star) || (!isStar && tl)) picked.put(x);
                }
                sub.put("records", picked);
            }
            if (cl) sub.put("clips", root.optJSONArray("clips"));
            if (sn) sub.put("snippets", root.optJSONArray("snippets"));
            if (va) sub.put("vault", root.optJSONArray("vault"));
            if (no) sub.put("notifications", root.optJSONArray("notifications"));
            if (bk) sub.put("bookmarks", root.optJSONArray("bookmarks"));

            boolean merge = !(rtl || rstar || rcl || rsn || rva || rno || rbk);
            if (merge) sub = mergedSub(db, sub);
            /* Every inserted row carries the origin device id. The old
               "_id > maxId before import" guess both missed rows returned by
               addClip/addNotification dedupe and mislabelled local rows. */
            int added = importSync(c, sub, src);
            Log.i(TAG, "applySync: added=" + added + " deleted=" + deleted);
            return added + deleted;
        } catch (Exception e) {
            Log.w(TAG, "applySync: " + e);
            return 0;
        }
    }

    /** Incremental key check for a LAN snapshot. Notifications are keyed by
     *  package + title + text + timestamp + origin, so identical notifications
     *  from two devices are both kept instead of being swallowed. */
    private JSONObject mergedSub(SQLiteDatabase db, JSONObject root) {
        JSONObject out = new JSONObject();
        try {
            out.put("records", mergeRecords(db, root.optJSONArray("records")));
            out.put("clips", mergeSimple(db, root.optJSONArray("clips"),
                    "clips", "text=?", new String[]{"text"}));
            out.put("snippets", mergeSimple(db, root.optJSONArray("snippets"),
                    "snippets", "text=?", new String[]{"text"}));
            out.put("vault", mergeSimple(db, root.optJSONArray("vault"),
                    "vault", "name=? AND account=?", new String[]{"name", "account"}));
            out.put("notifications", mergeSimple(db, root.optJSONArray("notifications"),
                    "notifications",
                    "package=? AND title=? AND text=? AND ABS(timestamp - ?) < 10000 "
                            + "AND IFNULL(src,'')=?",
                    new String[]{"pkg", "title", "text", "ts", "src"}));
            /* 书签簿以前漏在合并之外，默认配置下书签根本进不了 importSync。 */
            out.put("bookmarks", root.optJSONArray("bookmarks"));
        } catch (Throwable t) {
            Log.w(TAG, "mergedSub: " + t);
        }
        return out;
    }

    private static String effSrc(JSONObject x, String fallback) {
        String v = x == null ? "" : x.optString("src", "");
        return v.isEmpty() ? (fallback == null ? "" : fallback) : v;
    }

    private static void tagSrc(SQLiteDatabase db, String table, long id, String src) {
        if (id < 0 || src == null || src.isEmpty()) return;
        try {
            ContentValues cv = new ContentValues();
            cv.put("src", src);
            db.update(table, cv, "_id=?", new String[]{String.valueOf(id)});
        } catch (Throwable ignored) { }
    }

    /** LAN import. Writes src on the exact inserted row and bypasses the
     *  content dedupe inside addClip / addNotification (mergedSub already did
     *  the incremental check), so no synced record is silently dropped. */
    private synchronized int importSync(Context c, JSONObject root, String src) {
        SQLiteDatabase db = getWritableDatabase();
        int added = 0;
        try {
            JSONArray recs = root.optJSONArray("records");
            if (recs != null) for (int i = 0; i < recs.length(); i++) {
                JSONObject x = recs.optJSONObject(i);
                if (x == null) continue;
                String text = x.optString("text", "");
                if (text.isEmpty()) continue;
                JSONArray vs = x.optJSONArray("versions");
                List<String> list = new ArrayList<>();
                if (vs != null) for (int j = 0; j < vs.length(); j++) list.add(vs.optString(j, ""));
                if (list.isEmpty()) list.add(text);
                long ts = x.optLong("ts", System.currentTimeMillis());
                long id = insert(c, x.optString("app", "notes"), list,
                        ts - 1000L, ts, SOURCE_IMPORTED);
                if (id < 0) continue;
                tagSrc(db, "events", id, effSrc(x, src));
                if (x.optBoolean("starred")) setStar(id, true);
                if (x.optJSONArray("tags") != null) setTags(id, x.optJSONArray("tags"));
                if (!x.optString("note", "").isEmpty()) setNote(id, x.optString("note"));
                added++;
            }
            JSONArray clips = root.optJSONArray("clips");
            if (clips != null) for (int i = 0; i < clips.length(); i++) {
                JSONObject x = clips.optJSONObject(i);
                if (x == null) continue;
                String t = x.optString("text", "");
                if (t.isEmpty()) continue;
                ContentValues v = new ContentValues();
                v.put("text", t);
                v.put("timestamp", x.optLong("ts", System.currentTimeMillis()));
                v.put("pinned", x.optBoolean("pinned", false) ? 1 : 0);
                v.put("src", effSrc(x, src));
                v.put("grp", x.optString("group", ""));
                if (db.insert("clips", null, v) >= 0) added++;
            }
            JSONArray snips = root.optJSONArray("snippets");
            if (snips != null) for (int i = 0; i < snips.length(); i++) {
                JSONObject x = snips.optJSONObject(i);
                if (x == null) continue;
                long ts = x.optLong("ts", System.currentTimeMillis());
                ContentValues v = new ContentValues();
                v.put("text", x.optString("text", ""));
                v.put("grp", x.optString("group", ""));
                v.put("timestamp", ts);
                v.put("sort_order", x.optInt("order", (int) -ts));
                v.put("src", effSrc(x, src));
                v.put("tags", x.optJSONArray("tags") == null ? "[]" : x.optJSONArray("tags").toString());
                if (db.insert("snippets", null, v) >= 0) added++;
            }
            JSONArray vault = root.optJSONArray("vault");
            if (vault != null) for (int i = 0; i < vault.length(); i++) {
                JSONObject x = vault.optJSONObject(i);
                if (x == null) continue;
                long id = addVault(c, x);
                if (id < 0) continue;
                tagSrc(db, "vault", id, effSrc(x, src));
                added++;
            }
            JSONArray notes = root.optJSONArray("notifications");
            if (notes != null) for (int i = 0; i < notes.length(); i++) {
                JSONObject x = notes.optJSONObject(i);
                if (x == null) continue;
                String pkg = x.optString("pkg", "");
                if (pkg.isEmpty()) pkg = x.optString("app", "");
                ContentValues v = new ContentValues();
                v.put("package", pkg);
                v.put("title", x.optString("title", ""));
                v.put("text", x.optString("text", ""));
                v.put("category", x.optString("category", "other"));
                v.put("timestamp", x.optLong("ts", System.currentTimeMillis()));
                v.put("is_read", x.optBoolean("read", false) ? 1 : 0);
                v.put("src", effSrc(x, src));
                if (db.insert("notifications", null, v) >= 0) added++;
            }
            /* 书签簿也参与局域网同步；按 URL 去重，本地已有的不覆盖 */
            JSONArray bms = root.optJSONArray("bookmarks");
            if (bms != null) for (int i = 0; i < bms.length(); i++) {
                JSONObject x = bms.optJSONObject(i);
                if (x == null) continue;
                if (insertBookmarkRow(x, effSrc(x, src)) > 0) added++;
            }
        } catch (Throwable t) {
            Log.w(TAG, "importSync: " + t);
        }
        return added;
    }

    /** 外部（同步 / 备份）来的书签：URL 已存在则跳过，返回新行 id（0 = 未插入）。 */
    private long insertBookmarkRow(JSONObject x, String src) {
        try {
            String url = x.optString("url", "").trim();
            if (url.isEmpty()) return 0L;
            SQLiteDatabase db = getWritableDatabase();
            Cursor q = null;
            try {
                q = db.rawQuery("SELECT _id FROM bookmarks WHERE url=? LIMIT 1", new String[]{url});
                if (q != null && q.moveToFirst()) return 0L;
            } finally { if (q != null) q.close(); }
            ContentValues v = new ContentValues();
            String title = x.optString("title", "");
            v.put("title", title.isEmpty() ? url : title);
            v.put("url", url);
            v.put("folder", normFolder(x.optString("folder", "")));
            v.put("tags", x.optJSONArray("tags") == null ? "[]" : x.optJSONArray("tags").toString());
            v.put("summary", x.optString("summary", ""));
            long ts = x.optLong("ts", 0L);
            if (ts <= 0) ts = System.currentTimeMillis();
            v.put("timestamp", ts);
            v.put("created_at", x.optLong("createdAt", ts));
            v.put("is_read", x.optBoolean("read", false) ? 1 : 0);
            v.put("favicon", x.optString("favicon", ""));
            v.put("snapshot", x.optString("snapshot", ""));
            v.put("src", src == null ? "" : src);
            long id = db.insert("bookmarks", null, v);
            String f = v.getAsString("folder");
            if (f != null && !f.isEmpty()) addFolder(f);
            return id > 0 ? id : 0L;
        } catch (Throwable t) { return 0L; }
    }

    private long maxId(SQLiteDatabase db, String table) {
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT COALESCE(MAX(_id),0) FROM " + table, null);
            if (c != null && c.moveToFirst()) return c.getLong(0);
        } catch (Throwable ignored) { }
        finally { if (c != null) c.close(); }
        return 0L;
    }
    /* ---------------- 手动清理分类统计与执行 ---------------- */
    public synchronized JSONArray cleanupCategories(Context c) {
        JSONArray out = new JSONArray();
        SQLiteDatabase db = getReadableDatabase();
        addCat(out, "records", "时光轴记录", "未收藏的输入记录（收藏不会被自动清理）",
                countOf(db, "SELECT COUNT(*) FROM events WHERE starred=0"));
        addCat(out, "starred", "时光轴收藏", "已加星标的记录", countOf(db, "SELECT COUNT(*) FROM events WHERE starred=1"));
        addCat(out, "snippets", "摘要集", "常用文字片段", countOf(db, "SELECT COUNT(*) FROM snippets"));
        addCat(out, "notifications", "通知笺", "归档的通知记录", countOf(db, "SELECT COUNT(*) FROM notifications"));
        long cache = dirSize(c.getCacheDir());
        addCat(out, "cache", "文件与图片缓存", "应用缓存，约 " + (cache / 1024) + " KB", cache > 0 ? 1 : 0);
        java.io.File log = new java.io.File(c.getFilesDir(), "rewind-diag.log");
        addCat(out, "logs", "详细日志", "诊断日志（不含输入正文）", log.exists() && log.length() > 0 ? 1 : 0);
        return out;
    }

    private static void addCat(JSONArray a, String key, String label, String desc, long n) {
        try { a.put(new JSONObject().put("key", key).put("label", label)
                .put("desc", desc).put("count", n)); } catch (Throwable ignored) { }
    }
    private static long countOf(SQLiteDatabase db, String sql) {
        Cursor c = null;
        try { c = db.rawQuery(sql, null); return c != null && c.moveToFirst() ? c.getLong(0) : 0L; }
        catch (Throwable t) { return 0L; }
        finally { if (c != null) c.close(); }
    }
    private static long dirSize(java.io.File f) {
        if (f == null || !f.exists()) return 0L;
        if (f.isFile()) return f.length();
        long n = 0L;
        java.io.File[] kids = f.listFiles();
        if (kids != null) for (java.io.File k : kids) n += dirSize(k);
        return n;
    }

    /** Returns the number of rows actually removed. */
    public synchronized int cleanupSelected(Context c, JSONArray keys) {
        SQLiteDatabase db = getWritableDatabase();
        int n = 0;
        try {
            for (int i = 0; i < keys.length(); i++) {
                String k = keys.optString(i, "");
                switch (k) {
                    case "records": n += db.delete("events", "starred=0", null); break;
                    case "starred": n += db.delete("events", "starred=1", null); break;
                    case "snippets": n += db.delete("snippets", null, null); break;
                    case "notifications": n += db.delete("notifications", null, null); break;
                    case "cache":
                        deleteDir(c.getCacheDir()); n += 1; break;
                    case "logs":
                        java.io.File l = new java.io.File(c.getFilesDir(), "rewind-diag.log");
                        if (l.exists()) { l.delete(); n += 1; }
                        break;
                    default: break;
                }
            }
            db.delete("inputs", "event_id NOT IN (SELECT _id FROM events)", null);
        } catch (Throwable t) { Log.w(TAG, "cleanupSelected: " + t); }
        return n;
    }
    private static void deleteDir(java.io.File f) {
        if (f == null || !f.exists()) return;
        java.io.File[] kids = f.listFiles();
        if (kids != null) for (java.io.File k : kids) { if (k.isDirectory()) deleteDir(k); else k.delete(); }
    }

}

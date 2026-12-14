package app.rewind.tm;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

/**
 * R61：App 进程侧绑定 Shizuku UserService 的薄封装。
 * 只有用户已经授权 Shizuku 且服务在运行才会绑定；未授权时保持静默，
 * 由 StenographerService 原来的前台/透明页路径兜底。
 */
public final class ClipboardShizuku {
    private static final String TAG = "RewindClipBridge";
    private static IBinder sService;
    private static ServiceConnection sConn;
    private static boolean sBinding;
    private static rikka.shizuku.Shizuku.UserServiceArgs sArgs;
    private static android.content.Context sAppCtx;

    /** App 侧的回调 binder：UserService 收到系统剪贴板变化时 transact 到这里。 */
    private static final Binder sCallback = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws android.os.RemoteException {
            if (code == ClipboardUserService.TRANS_CHANGED) {
                try { data.enforceInterface(ClipboardUserService.DESCRIPTOR); }
                catch (Throwable ignored) { }
                Log.i(TAG, "shell clip callback in app");
                try { StenographerService.onShellClipChanged(); }
                catch (Throwable t) { Log.w(TAG, "callback failed: " + t); }
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

    private ClipboardShizuku() { }

    public static synchronized void start(Context c) {
        if (c == null) return;
        sAppCtx = c.getApplicationContext();
        if (available() || sBinding) return;
        try {
            if (!ShizukuShell.aliveFast() || !ShizukuShell.granted()) return;
        } catch (Throwable t) { return; }
        try {
            if (sArgs == null) {
                sArgs = new rikka.shizuku.Shizuku.UserServiceArgs(
                        new ComponentName(c.getPackageName(), ClipboardUserService.class.getName()))
                        .daemon(true)
                        .processNameSuffix("clipboard")
                        .version(61);
            }
            final ServiceConnection conn = new ServiceConnection() {
                @Override public void onServiceConnected(android.content.ComponentName n, IBinder b) {
                    if (b == null || !b.pingBinder()) {
                        synchronized (ClipboardShizuku.class) { sBinding = false; }
                        return;
                    }
                    synchronized (ClipboardShizuku.class) {
                        sService = b;
                        sBinding = false;
                    }
                    boolean ok = register();
                    Log.i(TAG, "user service connected, listener=" + ok);
                }
                @Override public void onServiceDisconnected(android.content.ComponentName n) {
                    synchronized (ClipboardShizuku.class) {
                        sService = null;
                        sBinding = false;
                    }
                }
            };
            sConn = conn;
            sBinding = true;
            rikka.shizuku.Shizuku.bindUserService(sArgs, conn);
            Log.i(TAG, "binding Shizuku clipboard service");
        } catch (Throwable t) {
            sBinding = false;
            Log.w(TAG, "bind failed: " + t);
        }
    }

    public static android.content.Context appContext() { return sAppCtx; }


    public static boolean available() {
        try {
            return sService != null && sService.isBinderAlive() && sService.pingBinder();
        } catch (Throwable t) { return false; }
    }

    private static boolean transact(int code, Parcel req, Parcel resp) {
        IBinder b = sService;
        if (b == null) return false;
        try {
            return b.transact(code, req, resp, 0);
        } catch (Throwable t) {
            Log.w(TAG, "transact " + code + " failed: " + t);
            return false;
        }
    }

    private static boolean register() {
        Parcel p = Parcel.obtain(), r = Parcel.obtain();
        try {
            p.writeInterfaceToken(ClipboardUserService.DESCRIPTOR);
            p.writeStrongBinder(sCallback);
            if (!transact(ClipboardUserService.TRANS_REGISTER, p, r)) return false;
            r.readException();
            return r.readInt() != 0;
        } catch (Throwable t) {
            Log.w(TAG, "register failed: " + t);
            return false;
        } finally {
            r.recycle(); p.recycle();
        }
    }

    /** 返回 null 表示读取失败（调用方应走兜底），"" 表示剪贴板确实为空。 */
    public static String read() {
        if (!available()) return null;
        Parcel p = Parcel.obtain(), r = Parcel.obtain();
        try {
            p.writeInterfaceToken(ClipboardUserService.DESCRIPTOR);
            if (!transact(ClipboardUserService.TRANS_READ, p, r)) return null;
            r.readException();
            return r.readString();
        } catch (Throwable t) {
            Log.w(TAG, "read failed: " + t);
            return null;
        } finally {
            r.recycle(); p.recycle();
        }
    }
}

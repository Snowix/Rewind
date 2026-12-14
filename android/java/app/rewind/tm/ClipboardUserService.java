package app.rewind.tm;

import android.content.ClipData;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.lang.reflect.Method;

/**
 * R61：运行在 Shizuku 进程（shell UID 2000）里的剪贴板读取对象。
 *
 * <p>注意：Shizuku UserService 不是 android.app.Service。Shizuku 的 ServiceStarter
 * 直接 new 这个类并强转成 IBinder，所以必须继承 Binder、提供无参构造，
 * 不能 extends Service（否则会抛 ClassCastException，服务永远起不来）。</p>
 *
 * <p>Android 10+ 拒绝后台普通应用读剪切板；透明补读页又会自己触发新的变更回调，
 * 形成"读了几十次却记录不到"的回环。参照开源项目 Jeric-X/syncclipboard-mobile：
 * 以 shell 身份反射系统 IClipboard binder，注册隐藏的 IOnPrimaryClipChangedListener，
 * 收到回调时立刻读内容。shell 不受前台限制，也不需要拉起任何 Activity。</p>
 *
 * <p>进程间协议刻意不用 AIDL（项目构建链没有 aidl 步骤），手动 transact：</p>
 * <ul>
 *   <li>TRANS_READ：读当前剪贴板文字，reply.writeString</li>
 *   <li>TRANS_REGISTER：data.readStrongBinder() 作为回调，注册系统监听</li>
 *   <li>TRANS_UNREGISTER：注销系统监听</li>
 *   <li>TRANS_CHANGED：服务主动通知 App 进程"剪贴板变了"</li>
 * </ul>
 */
public class ClipboardUserService extends Binder {
    private static final String TAG = "RewindClipSvc";
    static final String DESCRIPTOR = "app.rewind.tm.IClipboardUserService";
    static final String CLIP_DESCRIPTOR = "android.content.IOnPrimaryClipChangedListener";
    static final int TRANS_READ = IBinder.FIRST_CALL_TRANSACTION + 1;
    static final int TRANS_REGISTER = IBinder.FIRST_CALL_TRANSACTION + 2;
    static final int TRANS_UNREGISTER = IBinder.FIRST_CALL_TRANSACTION + 3;
    static final int TRANS_CHANGED = IBinder.FIRST_CALL_TRANSACTION + 1;
    private static final String SHELL_PKG = "com.android.shell";

    private Object mClipboard;
    private IBinder mClipboardBinder;
    private Object mSystemListener;
    private IBinder mAppCallback;

    public ClipboardUserService() {
        /* Shizuku 以 root 启动时 UserService 继承 UID 0，而 IClipboard 会校验
           callingPackage("com.android.shell") 与调用 UID 是否匹配，必须降到 shell。 */
        if (android.os.Process.myUid() == 0) {
            try {
                android.system.Os.setgid(2000);
                android.system.Os.setuid(2000);
                Log.i(TAG, "UID switched root(0) -> shell(2000)");
            } catch (Throwable t) {
                Log.w(TAG, "cannot switch to shell: " + t);
            }
        }
        ensureClipboard();
        Log.i(TAG, "user service created, uid=" + android.os.Process.myUid());
    }

    /** 取得 IClipboard 代理；ClipboardService 重启后旧 binder 会失效，需要重取。 */
    private Object ensureClipboard() {
        if (mClipboard != null && mClipboardBinder != null
                && mClipboardBinder.isBinderAlive() && mClipboardBinder.pingBinder()) {
            return mClipboard;
        }
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder b = (IBinder) sm.getMethod("getService", String.class)
                    .invoke(null, "clipboard");
            if (b == null) {
                Log.e(TAG, "ServiceManager has no clipboard service");
                mClipboard = null;
                mClipboardBinder = null;
                return null;
            }
            Class<?> stub = Class.forName("android.content.IClipboard$Stub");
            mClipboard = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
            mClipboardBinder = b;
            Log.i(TAG, "clipboard service acquired");
            return mClipboard;
        } catch (Throwable t) {
            Log.e(TAG, "cannot acquire clipboard service: " + t);
            mClipboard = null;
            mClipboardBinder = null;
            return null;
        }
    }

    /** 适配各 Android 版本上 IClipboard 方法签名不一致的问题。 */
    private Object[] argsFor(Class<?>[] types, Object listener) {
        Object[] args = new Object[types.length];
        boolean listenerSet = false;
        int strings = 0;
        for (int i = 0; i < types.length; i++) {
            Class<?> t = types[i];
            if (listener != null && !listenerSet && CLIP_DESCRIPTOR.equals(t.getName())) {
                args[i] = listener;
                listenerSet = true;
            } else if (t == String.class) {
                args[i] = strings++ == 0 ? SHELL_PKG : null;
            } else if (t == int.class || t == Integer.class) {
                args[i] = 0;
            } else if (t == long.class || t == Long.class) {
                args[i] = 0L;
            } else if (t == boolean.class || t == Boolean.class) {
                args[i] = false;
            } else {
                return null;
            }
        }
        return listener == null || listenerSet ? args : null;
    }

    /** 反射调用 IClipboard 上的方法，按参数个数从多到少试。 */
    private Object invokeClip(String name, Object listener, boolean throwOnFail) throws Exception {
        Object c = ensureClipboard();
        if (c == null) {
            if (throwOnFail) throw new IllegalStateException("clipboard service unavailable");
            return null;
        }
        Method[] all = c.getClass().getMethods();
        Method[] sorted = new Method[all.length];
        int n = 0;
        for (Method m : all) if (m.getName().equals(name)) sorted[n++] = m;
        java.util.Arrays.sort(sorted, 0, n, (x, y) -> {
            int a = x == null ? -1 : x.getParameterCount();
            int b = y == null ? -1 : y.getParameterCount();
            return Integer.compare(b, a);
        });
        Exception last = null;
        for (int i = 0; i < n; i++) {
            Method m = sorted[i];
            if (m == null) continue;
            Object[] args = argsFor(m.getParameterTypes(), listener);
            if (args == null) continue;
            try {
                return m.invoke(c, args);
            } catch (Throwable t) {
                last = t instanceof Exception ? (Exception) t : new RuntimeException(t);
            }
        }
        if (throwOnFail) throw last == null
                ? new NoSuchMethodException(name) : last;
        return null;
    }

    /** shell 进程里直读，不受前台限制；返回 null 表示读取失败，"" 表示剪贴板为空。 */
    private String readText() {
        try {
            ClipData cd = (ClipData) invokeClip("getPrimaryClip", null, true);
            if (cd == null || cd.getItemCount() == 0) return "";
            ClipData.Item item = cd.getItemAt(0);
            CharSequence cs = item.getText();
            if (cs == null) {
                /* 富文本/URI 用 coerceToText；UserService 没有 Context，
                   通过隐藏 API 拿当前 Application（Shizuku 进程无隐藏 API 限制）。 */
                try {
                    Class<?> at = Class.forName("android.app.ActivityThread");
                    Object app = at.getMethod("currentApplication").invoke(null);
                    if (app instanceof android.content.Context)
                        cs = item.coerceToText((android.content.Context) app);
                } catch (Throwable ignored) { }
            }
            return cs == null ? "" : cs.toString();
        } catch (Throwable t) {
            Log.w(TAG, "read failed: " + t);
            return null;
        }
    }

    /** 系统隐藏监听：不 linkToDeath、不转 Any，只把 1 号事务转发给 App。 */
    private final Binder mListenerBinder = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws android.os.RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                if (reply != null) reply.writeString(CLIP_DESCRIPTOR);
                return true;
            }
            if (code == IBinder.FIRST_CALL_TRANSACTION) {
                try { data.enforceInterface(CLIP_DESCRIPTOR); } catch (Throwable ignored) { }
                Log.i(TAG, "system clip callback received");
                notifyApp();
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

    private void notifyApp() {
        IBinder cb = mAppCallback;
        if (cb == null) { Log.w(TAG, "no app callback"); return; }
        Log.i(TAG, "notifying app");
        Parcel p = Parcel.obtain();
        try {
            p.writeInterfaceToken(DESCRIPTOR);
            cb.transact(TRANS_CHANGED, p, null, IBinder.FLAG_ONEWAY);
        } catch (Throwable t) {
            Log.w(TAG, "notify app failed: " + t);
        } finally {
            p.recycle();
        }
    }

    private boolean setListener(boolean add) {
        try {
            Object listener = null;
            if (add) {
                if (mSystemListener == null) {
                    Class<?> stub = Class.forName(
                            "android.content.IOnPrimaryClipChangedListener$Stub");
                    mSystemListener = stub.getMethod("asInterface", IBinder.class)
                            .invoke(null, mListenerBinder);
                }
                listener = mSystemListener;
            }
            invokeClip(add ? "addPrimaryClipChangedListener" : "removePrimaryClipChangedListener",
                    listener, true);
            Log.i(TAG, add ? "clipboard listener registered (shell)" : "clipboard listener removed");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "setListener(" + add + ") failed: " + t);
            return false;
        }
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws android.os.RemoteException {
        if (code == INTERFACE_TRANSACTION) {
            if (reply != null) reply.writeString(DESCRIPTOR);
            return true;
        }
        try {
            if (code == TRANS_READ) {
                data.enforceInterface(DESCRIPTOR);
                String text = readText();
                if (reply != null) { reply.writeNoException(); reply.writeString(text); }
                return true;
            }
            if (code == TRANS_REGISTER) {
                data.enforceInterface(DESCRIPTOR);
                mAppCallback = data.readStrongBinder();
                boolean ok = setListener(true);
                if (reply != null) { reply.writeNoException(); reply.writeInt(ok ? 1 : 0); }
                return true;
            }
            if (code == TRANS_UNREGISTER) {
                data.enforceInterface(DESCRIPTOR);
                boolean ok = setListener(false);
                mAppCallback = null;
                if (reply != null) { reply.writeNoException(); reply.writeInt(ok ? 1 : 0); }
                return true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "onTransact " + code + ": " + t);
            if (reply != null) {
                reply.writeNoException();
                reply.writeInt(0);
                reply.writeString("");
            }
            return true;
        }
        return super.onTransact(code, data, reply, flags);
    }
}

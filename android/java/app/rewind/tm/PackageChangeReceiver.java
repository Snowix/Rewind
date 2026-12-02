package app.rewind.tm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 应用装上/卸掉/更新时清掉图标与名称缓存，并让网页层重新拉一次数据。
 *
 * 之前的坑：{@link AppCatalog} 把「取不到图标」的空结果也缓存了，应用卸载
 * 再装回来时缓存里仍然是空串，于是【应用管理】里手动添加的应用永远没有图标；
 * 重装后应用名也可能变，网页层还拿着旧数据。
 */
public class PackageChangeReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        try {
            if (i == null || c == null) return;
            String pkg = i.getData() == null ? "" : i.getData().getSchemeSpecificPart();
            AppCatalog.forget(pkg);
            /* PACKAGE_REPLACED 之外也整体清一次：卸载会把图标/标签一起带走，
               留着旧缓存没有意义，反而会喂给界面过期数据。 */
            if (!Intent.ACTION_PACKAGE_REPLACED.equals(i.getAction())) AppCatalog.clearIcons();
        } catch (Throwable ignored) { }
    }
}

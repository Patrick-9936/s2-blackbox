package top.niunaijun.blackbox.core.system.pm.installer;


import java.io.File;
import java.io.IOException;

import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.core.system.pm.BPackageSettings;
import top.niunaijun.blackbox.entity.pm.InstallOption;
import top.niunaijun.blackbox.utils.FileUtils;
import top.niunaijun.blackbox.utils.NativeUtils;


public class CopyExecutor implements Executor {

    @Override
    public int exec(BPackageSettings ps, InstallOption option, int userId) {
        if ("com.axlebolt.standoff2".equals(ps.pkg.packageName)) {
            // No-copy install for Standoff 2: reuse the real installed APK and native libs
            // through symlinks (saves ~350 MB of disk space inside the container).
            try {
                android.content.pm.ApplicationInfo ai = top.niunaijun.blackbox.BlackBoxCore
                        .getContext().getPackageManager().getApplicationInfo(ps.pkg.packageName, 0);
                File libDir = BEnvironment.getAppLibDir(ps.pkg.packageName);
                if (libDir.exists() || android.system.Os.lstat(libDir.getAbsolutePath()) != null) {
                    FileUtils.deleteDir(libDir);
                }
                FileUtils.mkdirs(BEnvironment.getAppDir(ps.pkg.packageName).getAbsolutePath());
                android.system.Os.symlink(ai.nativeLibraryDir, libDir.getAbsolutePath());

                File newFile = BEnvironment.getBaseApkDir(ps.pkg.packageName);
                if (newFile.exists() || android.system.Os.lstat(newFile.getAbsolutePath()) != null) {
                    newFile.delete();
                }
                android.system.Os.symlink(ai.sourceDir, newFile.getAbsolutePath());
                ps.pkg.baseCodePath = newFile.getAbsolutePath();
                return 0;
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }
        try {
            if (!option.isFlag(InstallOption.FLAG_SYSTEM)) {
                NativeUtils.copyNativeLib(new File(ps.pkg.baseCodePath), BEnvironment.getAppLibDir(ps.pkg.packageName));
            }
        } catch (Exception e) {
            e.printStackTrace();
            return -1;
        }
        if (option.isFlag(InstallOption.FLAG_STORAGE)) {
            
            File origFile = new File(ps.pkg.baseCodePath);
            File newFile = BEnvironment.getBaseApkDir(ps.pkg.packageName);
            try {
                if (option.isFlag(InstallOption.FLAG_URI_FILE)) {
                    boolean b = FileUtils.renameTo(origFile, newFile);
                    if (!b) {
                        FileUtils.copyFile(origFile, newFile);
                    }
                } else {
                    FileUtils.copyFile(origFile, newFile);
                }
                newFile.setReadOnly();
                
                ps.pkg.baseCodePath = newFile.getAbsolutePath();
            } catch (IOException e) {
                e.printStackTrace();
                return -1;
            }
        } else if (option.isFlag(InstallOption.FLAG_SYSTEM)) {
            
        }
        return 0;
    }
}

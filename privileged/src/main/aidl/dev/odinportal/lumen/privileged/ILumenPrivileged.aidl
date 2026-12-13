package dev.odinportal.lumen.privileged;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import dev.odinportal.lumen.privileged.ServiceInfo;

interface ILumenPrivileged {
    ServiceInfo info() = 1;

    Bundle readSnapshot() = 2;

    void attach(IBinder clientToken) = 3;

    int freezeApp(String packageName) = 4;

    int unfreezeApp(String packageName) = 5;

    int runState(String packageName) = 6;

    int enableOwnAccessibilityService() = 7;

    int taskIdOf(String packageName) = 8;

    String[] listAppData(String path) = 9;

    ParcelFileDescriptor openAppData(String path, boolean write) = 10;

    boolean makeAppDataFolder(String path) = 11;

    oneway void destroy() = 16777114;
}

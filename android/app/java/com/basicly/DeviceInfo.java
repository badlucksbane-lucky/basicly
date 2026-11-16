package com.basicly;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Environment;
import android.os.StatFs;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * The phone behind the battery and disk_usage tools (Tools.Device): the sticky ACTION_BATTERY_CHANGED intent
 * (what BatteryManager broadcasts; no receiver is registered, no permission needed) and StatFs. Formatting and
 * the path allow-list are in the pure core (Tools), so they are unit-tested.
 */
final class DeviceInfo implements Tools.Device {
    private final Context ctx;

    DeviceInfo(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    @Override public Tools.BatteryState battery() throws Exception {
        Intent i = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (i == null) throw new Exception("no battery information");
        int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
        int plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        int temp = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);   // tenths of a degree C
        Log.i(Engine.TAG, "battery raw: level " + level + " scale " + scale + " status " + status + " plugged " + plugged + " temperature " + temp);
        return new Tools.BatteryState(Tools.batteryPercent(level, scale), Tools.batteryStatus(status),
                temp == Integer.MIN_VALUE ? 0.0 : temp / 10.0, Tools.batteryPlugged(plugged));
    }

    @Override public Tools.DiskStat stat(String path) {
        StatFs s = new StatFs(path);
        Tools.DiskStat d = new Tools.DiskStat(s.getTotalBytes(), s.getFreeBytes(), s.getAvailableBytes());
        Log.i(Engine.TAG, "statfs raw " + path + ": total " + d.total + " free " + d.free + " avail " + d.avail
                + " bytes (1K blocks: total " + d.total / 1024 + " used " + d.used() / 1024 + " avail " + d.avail / 1024 + ")");
        return d;
    }

    @Override public String sharedStorage() {
        return Environment.getExternalStorageDirectory().getPath();     // /storage/emulated/0
    }

    @Override public List<String> appDirs() {
        List<String> l = new ArrayList<>();
        File ext = ctx.getExternalFilesDir(null);
        if (ext != null) l.add(ext.getPath());                           // /storage/emulated/0/Android/data/com.basicly/files
        l.add(ctx.getFilesDir().getPath());                              // /data/user/0/com.basicly/files
        return l;
    }
}

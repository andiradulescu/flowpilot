package ai.flow.flowy;

import android.app.Service;
import android.content.Context;
import android.os.IBinder;
import android.content.Intent;
import android.util.Log;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.annotation.SuppressLint;

import java.util.HashMap;

class PandaInstance implements Runnable {
    private int fd;
    public PandaInstance(int fd) {
        this.fd = fd;
    }
    @Override
    public void run(){
        ServicePandad.nativeStart(this.fd);
    }
}

public class ServicePandad extends Service {

    private static final String TAG = "ServicePandad";
    private Thread applicationThread = null;

    // Create unique permission action string using hashcode to avoid conflicts
    private static final String ACTION_USB_PERMISSION_BASE = "ai.flow.flowy.USB_PERMISSION.";
    private final String ACTION_USB_PERMISSION = ACTION_USB_PERMISSION_BASE + hashCode();
    private PendingIntent mPermissionIntent = null;

    private BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (ACTION_USB_PERMISSION.equals(action)) {
                synchronized (this) {
                    UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                        if (device != null) {
                            // Permission granted handling
                            UsbManager usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
                            UsbDeviceConnection usbDeviceConnection = usbManager.openDevice(device);
                            if (usbDeviceConnection != null) {
                                Log.i(TAG, "Permission granted for serial " + usbDeviceConnection.getSerial());
                                PandaInstance pandaInstance = new PandaInstance(usbDeviceConnection.getFileDescriptor());
                                new Thread(pandaInstance).start();
                            }
                        }
                    } else {
                        Log.w(TAG, "Permission denied for device " + device);
                    }
                }
            }
        }
    };

    @SuppressLint("UnspecifiedImmutableFlag")
    private void registerUsbReceiver() {
        if (mPermissionIntent == null) {
            final Context context = getApplicationContext();
            if (context != null) {
                // Handle different Android versions appropriately
                if (Build.VERSION.SDK_INT >= 31) {
                    mPermissionIntent = PendingIntent.getBroadcast(context, 0,
                        new Intent(ACTION_USB_PERMISSION),
                        PendingIntent.FLAG_IMMUTABLE);
                } else {
                    mPermissionIntent = PendingIntent.getBroadcast(context, 0,
                        new Intent(ACTION_USB_PERMISSION), 0);
                }

                IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
                filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
                filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);

                if (Build.VERSION.SDK_INT >= 34) {
                    // RECEIVER_NOT_EXPORTED is required on Android 14
                    context.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    context.registerReceiver(usbReceiver, filter);
                }
            }
        }
    }

    private void maybeRequestUSBPermission(UsbDevice device, Context context) {
        if (device == null) return;

        UsbManager usbManager = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        if (usbManager.hasPermission(device)) {
            // Already have permission, handle device
            UsbDeviceConnection connection = usbManager.openDevice(device);
            if (connection != null) {
                PandaInstance pandaInstance = new PandaInstance(connection.getFileDescriptor());
                new Thread(pandaInstance).start();
            }
            return;
        }

        // Check if device is a Panda
        boolean isValidVendorId = (device.getVendorId() == 0xbbaa || device.getVendorId() == 0x3801);
        boolean isValidProductId = (device.getProductId() == 0xddee || device.getProductId() == 0xddcc);

        if (isValidVendorId && isValidProductId) {
            Log.i(TAG, "Requesting permission for Panda device");
            usbManager.requestPermission(device, mPermissionIntent);
        }
    }

    public int startType() {
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent arg0) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        System.loadLibrary("pandad");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (applicationThread != null) {
            return startType();
        }

        // Register USB receiver
        registerUsbReceiver();

        // Check already connected devices
        UsbManager manager = (UsbManager) getSystemService(Context.USB_SERVICE);
        HashMap<String, UsbDevice> deviceList = manager.getDeviceList();
        for (UsbDevice device : deviceList.values()) {
            maybeRequestUSBPermission(device, this);
        }

        return startType();
    }

    public static void start(Context ctx) {
        Intent serviceIntent = new Intent(ctx, ServicePandad.class);
        ctx.startService(serviceIntent);
    }

    @Override
    public void onDestroy() {
        nativeStop();
        if (mPermissionIntent != null) {
            unregisterReceiver(usbReceiver);
            mPermissionIntent = null;
        }
        super.onDestroy();
    }

    // Native part
    public static native void nativeStart(int fd);
    public static native void nativeStop();
}

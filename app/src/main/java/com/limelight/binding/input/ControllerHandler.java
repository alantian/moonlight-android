package com.limelight.binding.input;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.content.Context;
import android.hardware.BatteryState;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.input.InputManager;
import android.hardware.lights.Light;
import android.hardware.lights.LightState;
import android.hardware.lights.LightsManager;
import android.hardware.lights.LightsRequest;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.media.AudioAttributes;
import android.os.Build;
import android.os.CombinedVibration;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.SparseArray;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.widget.Toast;

import com.limelight.LimeLog;
import com.limelight.binding.audio.DualSenseHaptics;
import com.limelight.R;
import com.limelight.utils.UiHelper;
import com.limelight.binding.input.driver.AbstractController;
import com.limelight.binding.input.driver.AbstractXboxController;
import com.limelight.binding.input.driver.UsbDriverListener;
import com.limelight.binding.input.driver.UsbDriverService;
import com.limelight.nvstream.NvConnection;
import com.limelight.nvstream.input.ControllerPacket;
import com.limelight.nvstream.input.SteamControllerAttributes;
import com.limelight.nvstream.input.MouseButtonPacket;
import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.ui.GameGestures;
import com.limelight.utils.Vector2d;

import org.cgutman.shieldcontrollerextensions.SceChargingState;
import org.cgutman.shieldcontrollerextensions.SceConnectionType;
import org.cgutman.shieldcontrollerextensions.SceManager;

import java.lang.reflect.InvocationTargetException;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;

public class ControllerHandler implements InputManager.InputDeviceListener, UsbDriverListener {

    private static final int MAXIMUM_BUMPER_UP_DELAY_MS = 100;

    private static final int START_DOWN_TIME_MOUSE_MODE_MS = 750;

    private static final int MINIMUM_BUTTON_DOWN_TIME_MS = 25;

    private static final int EMULATING_SPECIAL = 0x1;
    private static final int EMULATING_SELECT = 0x2;
    private static final int EMULATING_TOUCHPAD = 0x4;

    private static final short MAX_GAMEPADS = 16; // Limited by bits in activeGamepadMask

    private static final int BATTERY_RECHECK_INTERVAL_MS = 120 * 1000;

    // Rumble effects are 60 second one-shots, so an unchanged rumble state is re-sent
    // this often to keep it going
    private static final int RUMBLE_REFRESH_INTERVAL_MS = 30 * 1000;

    @SuppressLint("InlinedApi")
    private static final Map<Integer, Integer> ANDROID_TO_LI_BUTTON_MAP = Map.ofEntries(
            Map.entry(KeyEvent.KEYCODE_BUTTON_A, ControllerPacket.A_FLAG),
            Map.entry(KeyEvent.KEYCODE_BUTTON_B, ControllerPacket.B_FLAG),
            Map.entry(KeyEvent.KEYCODE_BUTTON_X, ControllerPacket.X_FLAG),
            Map.entry(KeyEvent.KEYCODE_BUTTON_Y, ControllerPacket.Y_FLAG),
            Map.entry(KeyEvent.KEYCODE_DPAD_UP, ControllerPacket.UP_FLAG),
            Map.entry(KeyEvent.KEYCODE_DPAD_DOWN, ControllerPacket.DOWN_FLAG),
            Map.entry(KeyEvent.KEYCODE_DPAD_LEFT, ControllerPacket.LEFT_FLAG),
            Map.entry(KeyEvent.KEYCODE_DPAD_RIGHT, ControllerPacket.RIGHT_FLAG),
            Map.entry(KeyEvent.KEYCODE_DPAD_UP_LEFT, ControllerPacket.UP_FLAG | ControllerPacket.LEFT_FLAG),
            Map.entry(KeyEvent.KEYCODE_DPAD_UP_RIGHT, ControllerPacket.UP_FLAG | ControllerPacket.RIGHT_FLAG),
            Map.entry(KeyEvent.KEYCODE_DPAD_DOWN_LEFT, ControllerPacket.DOWN_FLAG | ControllerPacket.LEFT_FLAG),
            Map.entry(KeyEvent.KEYCODE_DPAD_DOWN_RIGHT, ControllerPacket.DOWN_FLAG | ControllerPacket.RIGHT_FLAG),
            Map.entry(KeyEvent.KEYCODE_BUTTON_L1, ControllerPacket.LB_FLAG),
            Map.entry(KeyEvent.KEYCODE_BUTTON_R1, ControllerPacket.RB_FLAG),
            Map.entry(KeyEvent.KEYCODE_BUTTON_THUMBL, ControllerPacket.LS_CLK_FLAG),
            Map.entry(KeyEvent.KEYCODE_BUTTON_THUMBR, ControllerPacket.RS_CLK_FLAG),
            Map.entry(KeyEvent.KEYCODE_BUTTON_START, ControllerPacket.PLAY_FLAG),
            Map.entry(KeyEvent.KEYCODE_MENU, ControllerPacket.PLAY_FLAG),
            Map.entry(KeyEvent.KEYCODE_BUTTON_SELECT, ControllerPacket.BACK_FLAG),
            Map.entry(KeyEvent.KEYCODE_BACK, ControllerPacket.BACK_FLAG),
            Map.entry(KeyEvent.KEYCODE_BUTTON_MODE, ControllerPacket.SPECIAL_BUTTON_FLAG),

            // This is the Xbox Series X Share button
            Map.entry(KeyEvent.KEYCODE_MEDIA_RECORD, ControllerPacket.MISC_FLAG),

            // This is a weird one, but it's what Android does prior to 4.10 kernels
            // where DualShock/DualSense touchpads weren't mapped as separate devices.
            // https://android.googlesource.com/platform/frameworks/base/+/master/data/keyboards/Vendor_054c_Product_0ce6_fallback.kl
            // https://android.googlesource.com/platform/frameworks/base/+/master/data/keyboards/Vendor_054c_Product_09cc.kl
            Map.entry(KeyEvent.KEYCODE_BUTTON_1, ControllerPacket.TOUCHPAD_FLAG)

            // FIXME: Paddles?
    );

    private final Vector2d inputVector = new Vector2d();

    private final SparseArray<InputDeviceContext> inputDeviceContexts = new SparseArray<>();
    // SparseArray is main-thread state (put/remove from InputDevice events, lazy compaction
    // inside size()/valueAt()). Driver binder threads and the control-stream callbacks iterate
    // this immutable snapshot instead; it is rebuilt by the main thread after every change.
    private volatile InputDeviceContext[] inputDeviceContextSnapshot = new InputDeviceContext[0];

    private void refreshInputDeviceContextSnapshot() {
        InputDeviceContext[] snapshot = new InputDeviceContext[inputDeviceContexts.size()];
        for (int i = 0; i < snapshot.length; i++) {
            snapshot[i] = inputDeviceContexts.valueAt(i);
        }
        inputDeviceContextSnapshot = snapshot;
    }
    // Written from the Bluetooth binder thread, the main thread and the connection
    // callback thread; SparseArray's lazy compaction is not safe across them.
    private final ConcurrentHashMap<Integer, UsbDeviceContext> usbDeviceContexts = new ConcurrentHashMap<>();
    // Driver-fed IMUs (the Steam Controller) report at this rate; a request at or above it
    // passes every sample through. Lower rates are decimated with credits that a BLE
    // notification burst (one connection interval's worth) may spend at once.
    private static final int NATIVE_MOTION_RATE_HZ = 250;
    private static final long MOTION_BURST_WINDOW_NS = 16_000_000L;

    private final NvConnection conn;
    private final Activity activityContext;
    private final double stickDeadzone;
    // "Stick outer dead zone" (0 = off) and "Trigger dead zone" (-1 = Automatic: the device's
    // flat or 13%, 30% on pads with false-pressing triggers), as fractions
    private final float stickOuterDeadzone;
    private final float userTriggerDeadzone;
    private final InputDeviceContext defaultContext = new InputDeviceContext();
    private final GameGestures gestures;
    private final InputManager inputManager;
    private final Vibrator deviceVibrator;
    private final VibratorManager deviceVibratorManager;
    private final SensorManager deviceSensorManager;
    private final SceManager sceManager;
    private final Handler mainThreadHandler;
    // Null unless the user changed Rumble feel or Controller rumble intensity (stock rumble)
    private final RumbleShaper rumbleShaper;
    // Rumble feel = Haptic: a wired DualSense with 4-channel USB audio plays rumble on its voice coils
    private final boolean voiceCoilRumbleEnabled;
    private final Object[] rumbleBoostTokens = new Object[16];
    private final HandlerThread backgroundHandlerThread;
    private final Handler backgroundThreadHandler;
    private boolean hasGameController;
    private volatile boolean stopped = false;
    // Auto-reconnect: set while no host session has been told about our controllers (from the
    // dropped connection until resendControllerArrivals()). Gamepad state is held back meanwhile,
    // or the first state packet would reach the new session before the arrival and the host
    // would allocate a generic pad (no type, touchpad, motion, battery or haptics).
    private volatile boolean arrivalsPending = false;

    private final PreferenceConfiguration prefConfig;
    private short currentControllers, initialControllers;
    // The number masks are reserved from the main thread (InputDevice events) and from
    // driver binder threads (USB, Steam Controller BLE); one lock keeps two first-input
    // events from taking the same slot or losing a release. Removal callbacks also
    // hold this lock through native submission; stop cannot retire the handler
    // while an old removal is still able to affect the process-wide session.
    private final Object controllerMaskLock = new Object();
    // The stream lost input focus (setStreamFocus): reports from the in-app Steam Controller
    // drivers are dropped and the host's feedback for them is not played. Written under
    // controllerMaskLock; volatile for the feedback callbacks, which hold only driverFeedbackLock.
    private volatile boolean steamInputSuppressed;
    private final Object driverFeedbackLock = new Object();

    public ControllerHandler(Activity activityContext, NvConnection conn, GameGestures gestures, PreferenceConfiguration prefConfig) {
        this.activityContext = activityContext;
        this.conn = conn;
        this.gestures = gestures;
        this.prefConfig = prefConfig;
		
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            this.deviceVibratorManager = (VibratorManager) activityContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            this.deviceVibrator = (Vibrator) this.deviceVibratorManager.getDefaultVibrator();
        }
        else {
            this.deviceVibratorManager = null;
            this.deviceVibrator = (Vibrator) activityContext.getSystemService(Context.VIBRATOR_SERVICE);
        }
		
        this.deviceSensorManager = (SensorManager) activityContext.getSystemService(Context.SENSOR_SERVICE);
        this.inputManager = (InputManager) activityContext.getSystemService(Context.INPUT_SERVICE);
        this.mainThreadHandler = new Handler(Looper.getMainLooper());
        this.rumbleShaper = RumbleShaper.create(prefConfig.rumbleFeel, prefConfig.controllerRumbleIntensity);
        this.voiceCoilRumbleEnabled = RumbleShaper.FEEL_HAPTIC.equals(prefConfig.rumbleFeel) &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.M;
        for (int i = 0; i < rumbleBoostTokens.length; i++) {
            rumbleBoostTokens[i] = new Object();
        }

        // Create a HandlerThread to process battery state updates. These can be slow enough
        // that they lead to ANRs if we do them on the main thread.
        this.backgroundHandlerThread = new HandlerThread("ControllerHandler");
        this.backgroundHandlerThread.start();
        this.backgroundThreadHandler = new Handler(backgroundHandlerThread.getLooper());

        this.sceManager = new SceManager(activityContext);
        this.sceManager.start();

        int deadzonePercentage = prefConfig.deadzonePercentage;

        int[] ids = InputDevice.getDeviceIds();
        for (int id : ids) {
            InputDevice dev = InputDevice.getDevice(id);
            if (dev == null) {
                // This device was removed during enumeration
                continue;
            }
            if ((dev.getSources() & InputDevice.SOURCE_JOYSTICK) != 0 ||
                    (dev.getSources() & InputDevice.SOURCE_GAMEPAD) != 0) {
                // This looks like a gamepad, but we'll check X and Y to be sure
                if (getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_X) != null &&
                    getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_Y) != null) {
                    // This is a gamepad
                    hasGameController = true;
                }
            }
        }

        // 0% is a true zero: stick values are passed through untouched, so the host sees the
        // same values the controller reports. Android only delivers axis events on change, so
        // a resting stick that sits a step off-centre does not cause a stream of packets.
        this.stickDeadzone = innerStickRadius(deadzonePercentage);
        this.stickOuterDeadzone = prefConfig.stickOuterDeadzonePercentage / 100f;
        this.userTriggerDeadzone = prefConfig.triggerDeadzonePercentage < 0 ?
                -1f : prefConfig.triggerDeadzonePercentage / 100f;

        // Initialize the default context for events with no device
        defaultContext.leftStickXAxis = MotionEvent.AXIS_X;
        defaultContext.leftStickYAxis = MotionEvent.AXIS_Y;
        defaultContext.leftStickDeadzoneRadius = (float) stickDeadzone;
        defaultContext.rightStickXAxis = MotionEvent.AXIS_Z;
        defaultContext.rightStickYAxis = MotionEvent.AXIS_RZ;
        defaultContext.rightStickDeadzoneRadius = (float) stickDeadzone;
        defaultContext.leftTriggerAxis = MotionEvent.AXIS_BRAKE;
        defaultContext.rightTriggerAxis = MotionEvent.AXIS_GAS;
        defaultContext.hatXAxis = MotionEvent.AXIS_HAT_X;
        defaultContext.hatYAxis = MotionEvent.AXIS_HAT_Y;
        defaultContext.controllerNumber = (short) 0;
        defaultContext.assignedControllerNumber = true;
        defaultContext.external = false;

        // Some devices (GPD XD) have a back button which sends input events
        // with device ID == 0. This hits the default context which would normally
        // consume these. Instead, let's ignore them since that's probably the
        // most likely case.
        defaultContext.ignoreBack = true;
        applyUserTriggerDeadzone(defaultContext);

        // Get the initially attached set of gamepads. As each gamepad receives
        // its initial InputEvent, we will move these from this set onto the
        // currentControllers set which will allow them to properly unplug
        // if they are removed.
        initialControllers = getAttachedControllerMask(activityContext);

        // Register ourselves for input device notifications
        inputManager.registerInputDeviceListener(this, null);
    }

    private static InputDevice.MotionRange getMotionRangeForJoystickAxis(InputDevice dev, int axis) {
        InputDevice.MotionRange range;

        // First get the axis for SOURCE_JOYSTICK
        range = dev.getMotionRange(axis, InputDevice.SOURCE_JOYSTICK);
        if (range == null) {
            // Now try the axis for SOURCE_GAMEPAD
            range = dev.getMotionRange(axis, InputDevice.SOURCE_GAMEPAD);
        }

        return range;
    }

    @Override
    public void onInputDeviceAdded(int deviceId) {
        // Nothing happening here yet
    }

    @Override
    public void onInputDeviceRemoved(int deviceId) {
        synchronized (controllerMaskLock) {
            if (stopped) {
                return;
            }
            InputDeviceContext context = inputDeviceContexts.get(deviceId);
            if (context != null) {
                LimeLog.info("Removed controller: "+context.name+" ("+deviceId+")");
                cancelSystemTouchpadContacts(context);
                releaseWaveformHaptics(context);
                releaseVoiceCoilRumble(context);
                releaseControllerNumber(context);
                context.destroy();
                inputDeviceContexts.remove(deviceId);
                refreshInputDeviceContextSnapshot();
            }
        }
    }

    // This can happen when gaining/losing input focus with some devices.
    // Input devices that have a trackpad may gain/lose AXIS_RELATIVE_X/Y.
    @Override
    public void onInputDeviceChanged(int deviceId) {
        InputDevice device = InputDevice.getDevice(deviceId);
        if (device == null) {
            return;
        }

        // If we don't have a context for this device, we don't need to update anything
        InputDeviceContext existingContext = inputDeviceContexts.get(deviceId);
        if (existingContext == null) {
            return;
        }

        LimeLog.info("Device changed: "+existingContext.name+" ("+deviceId+")");

        releaseSystemTouchpad(existingContext);

        // Migrate the existing context into this new one by moving any stateful elements
        InputDeviceContext newContext = createInputDeviceContextForDevice(device);
        newContext.migrateContext(existingContext);
        inputDeviceContexts.put(deviceId, newContext);
        refreshInputDeviceContextSnapshot();
    }

    public void stop() {
        synchronized (controllerMaskLock) {
            if (stopped) {
                return;
            }

            releaseSystemTouchpads();
            // Wait for admitted removal callbacks, then suppress late ones before
            // native teardown allows a replacement stream to use the same slots.
            stopped = true;
        }

        // Unregister our input device callbacks
        inputManager.unregisterInputDeviceListener(this);

        for (int i = 0; i < inputDeviceContexts.size(); i++) {
            InputDeviceContext deviceContext = inputDeviceContexts.valueAt(i);
            deviceContext.destroy();
        }

        for (UsbDeviceContext deviceContext : usbDeviceContexts.values()) {
            deviceContext.destroy();
        }

        deviceVibrator.cancel();

        for (Object token : rumbleBoostTokens) {
            backgroundThreadHandler.removeCallbacksAndMessages(token);
        }

        synchronized (waveformHapticsLock) {
            // Closing the output also ends any synthesized rumble on it
            voiceCoilOwner = null;
            if (waveformHaptics != null) {
                waveformHaptics.close();
                waveformHaptics = null;
            }
            waveformHapticsEpoch++;
        }
    }

    /**
     * Auto-reconnect: the connection dropped and a new host session will follow. Rumble the dead
     * session started can't be stopped by the host any more, so stop it here. Controllers stay
     * as they are for the next session.
     */
    public void connectionLost() {
        synchronized (controllerMaskLock) {
            arrivalsPending = true;
        }
        for (short i = 0; i < 16; i++) {
            handleRumble(i, (short) 0, (short) 0);
            handleRumbleTriggers(i, (short) 0, (short) 0);
        }
    }

    /**
     * Auto-reconnect: a new host session started. It knows none of the controllers the old one
     * was told about, so report every assigned controller to it again: the arrival first, then
     * its current state (held back since {@link #connectionLost()}).
     */
    public void resendControllerArrivals() {
        synchronized (controllerMaskLock) {
            if (stopped) {
                return;
            }
            for (int i = 0; i < inputDeviceContexts.size(); i++) {
                InputDeviceContext context = inputDeviceContexts.valueAt(i);
                if (context.assignedControllerNumber) {
                    context.sendControllerArrival();
                }
            }
            for (UsbDeviceContext context : usbDeviceContexts.values()) {
                if (context.assignedControllerNumber) {
                    context.sendControllerArrival();
                }
            }

            arrivalsPending = false;

            for (int i = 0; i < inputDeviceContexts.size(); i++) {
                InputDeviceContext context = inputDeviceContexts.valueAt(i);
                if (context.assignedControllerNumber) {
                    sendControllerInputPacket(context);
                }
            }
            for (UsbDeviceContext context : usbDeviceContexts.values()) {
                if (context.assignedControllerNumber) {
                    sendControllerInputPacket(context);
                }
            }
            // On-screen controller / device-less input: only if something is held, since a
            // neutral one never announced itself to the host before either
            if (defaultContext.inputMap != 0 || defaultContext.leftTrigger != 0 || defaultContext.rightTrigger != 0 ||
                    defaultContext.leftStickX != 0 || defaultContext.leftStickY != 0 ||
                    defaultContext.rightStickX != 0 || defaultContext.rightStickY != 0) {
                sendControllerInputPacket(defaultContext);
            }
        }
    }

    public void destroy() {
        if (!stopped) {
            stop();
        }

        sceManager.stop();
        backgroundHandlerThread.quit();
    }

    public void disableSensors() {
        for (int i = 0; i < inputDeviceContexts.size(); i++) {
            InputDeviceContext deviceContext = inputDeviceContexts.valueAt(i);
            deviceContext.disableSensors();
        }
    }

    public void enableSensors() {
        if (stopped) {
            return;
        }

        for (int i = 0; i < inputDeviceContexts.size(); i++) {
            InputDeviceContext deviceContext = inputDeviceContexts.valueAt(i);
            deviceContext.enableSensors();
        }
    }

    /**
     * Stream input focus, for the controllers fed by the in-app Steam Controller drivers
     * (main thread). Android stops delivering a gamepad's events to a window that lost focus;
     * these drivers read the controller themselves and kept forwarding it, and playing the
     * host's rumble, while a dialog, the notification shade or another app was in front.
     * Losing focus releases what the host holds, as the desktop client does
     * (SteamControllerHost::notifyWindowFocus): a neutral state, every contact on both pads
     * cancelled, a zero gyro sample (the host keeps the last one alive) and motors off. Until
     * focus returns their reports are dropped and the host's rumble and haptics are not
     * played; then each driver resends its state, and a DOWN for every finger still resting
     * on a pad, with its next report.
     */
    public void setStreamFocus(boolean focused) {
        List<AbstractController> silenced = new ArrayList<>();
        int steamControllers = 0;
        synchronized (controllerMaskLock) {
            if (stopped || steamInputSuppressed == !focused) {
                return;
            }
            // Driver reports take this lock before they check the flag, so none can land
            // behind the neutral state below, and none is dropped once a replay was asked for.
            steamInputSuppressed = !focused;
            for (UsbDeviceContext context : usbDeviceContexts.values()) {
                if (context.device.getType() != MoonBridge.LI_CTYPE_STEAM) {
                    continue;
                }
                steamControllers++;
                if (focused) {
                    // Lock-free: the driver's link thread may be waiting for this lock.
                    context.device.requestInputReplay();
                    continue;
                }
                silenced.add(context.device);
                // A context without a number never reached the host: nothing to release.
                if (!context.assignedControllerNumber) {
                    continue;
                }
                context.inputMap = 0;
                context.leftTrigger = context.rightTrigger = 0;
                context.leftStickX = context.leftStickY = 0;
                context.rightStickX = context.rightStickY = 0;
                sendControllerInputPacket(context);
                conn.sendControllerTouchEvent2((byte)context.controllerNumber, MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, (byte)0, 0, 0, 0, 0);
                conn.sendControllerTouchEvent2((byte)context.controllerNumber, MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, (byte)1, 0, 0, 0, 0);
                boolean gyroEnabled;
                synchronized (context) {
                    gyroEnabled = context.gyroReportRateHz != 0;
                }
                if (gyroEnabled) {
                    conn.sendControllerMotionEvent((byte)context.controllerNumber, MoonBridge.LI_MOTION_TYPE_GYRO, 0, 0, 0);
                }
            }
        }
        if (steamControllers != 0) {
            // A stream log then shows why a Steam Controller went quiet.
            LimeLog.info("Steam Controller input " + (focused ? "resumed: the stream has focus again" : "released: the stream lost focus"));
        }

        // Motors off under the feedback monitor, outside the lifecycle lock (see stop()): a
        // host rumble admitted before the flag was set finishes first, later ones are dropped.
        synchronized (driverFeedbackLock) {
            if (stopped) {
                return;
            }
            for (AbstractController device : silenced) {
                device.rumble((short) 0, (short) 0);
                device.rumbleTriggers((short) 0, (short) 0);
            }
        }
    }

    /** The stream is unfocused and this controller is fed by an in-app Steam Controller driver. */
    private boolean suppressedForFocus(GenericControllerContext context) {
        return steamInputSuppressed && context instanceof UsbDeviceContext
                && ((UsbDeviceContext) context).device.getType() == MoonBridge.LI_CTYPE_STEAM;
    }

    private static boolean hasJoystickAxes(InputDevice device) {
        return (device.getSources() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK &&
                getMotionRangeForJoystickAxis(device, MotionEvent.AXIS_X) != null &&
                getMotionRangeForJoystickAxis(device, MotionEvent.AXIS_Y) != null;
    }

    private static boolean hasGamepadButtons(InputDevice device) {
        return (device.getSources() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD;
    }

    public static boolean isGameControllerDevice(InputDevice device) {
        if (device == null) {
            return true;
        }

        if (hasJoystickAxes(device) || hasGamepadButtons(device)) {
            // Has real joystick axes or gamepad buttons
            return true;
        }

        // HACK for https://issuetracker.google.com/issues/163120692
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.R) {
            if (device.getId() == -1) {
                // This "virtual" device could be input from any of the attached devices.
                // Look to see if any gamepads are connected.
                int[] ids = InputDevice.getDeviceIds();
                for (int id : ids) {
                    InputDevice dev = InputDevice.getDevice(id);
                    if (dev == null) {
                        // This device was removed during enumeration
                        continue;
                    }

                    // If there are any gamepad devices connected, we'll
                    // report that this virtual device is a gamepad.
                    if (hasJoystickAxes(dev) || hasGamepadButtons(dev)) {
                        return true;
                    }
                }
            }
        }

        // Otherwise, we'll try anything that claims to be a non-alphabetic keyboard
        return device.getKeyboardType() != InputDevice.KEYBOARD_TYPE_ALPHABETIC;
    }

    // Mask of the slots in getAttachedControllerMask() that are PlayStation controllers.
    // Sent to Vibeshine as the psmap launch hint (it waits for the virtual DualSense and
    // its audio endpoint before starting the game). The USB driver only claims Xbox pads.
    public static short getAttachedPlayStationControllerMask(Context context) {
        int count = 0;
        short mask = 0;

        InputManager im = (InputManager) context.getSystemService(Context.INPUT_SERVICE);
        for (int id : im.getInputDeviceIds()) {
            InputDevice dev = im.getInputDevice(id);
            if (dev == null) {
                continue;
            }

            if (hasJoystickAxes(dev)) {
                if (dev.getVendorId() == 0x054c || // Sony
                        MoonBridge.guessControllerType(dev.getVendorId(), dev.getProductId()) == MoonBridge.LI_CTYPE_PS) {
                    mask |= 1 << count;
                }
                count++;
            }
        }

        return mask;
    }

    public static short getAttachedControllerMask(Context context) {
        int count = 0;
        short mask = 0;

        // Count all input devices that are gamepads
        InputManager im = (InputManager) context.getSystemService(Context.INPUT_SERVICE);
        for (int id : im.getInputDeviceIds()) {
            InputDevice dev = im.getInputDevice(id);
            if (dev == null) {
                continue;
            }

            if (hasJoystickAxes(dev)) {
                LimeLog.info("Counting InputDevice: "+dev.getName());
                mask |= 1 << count++;
            }
        }

        // Count all USB devices that match our drivers
        if (PreferenceConfiguration.readPreferences(context).usbDriver) {
            UsbManager usbManager = (UsbManager) context.getSystemService(Context.USB_SERVICE);
            if (usbManager != null) {
                for (UsbDevice dev : usbManager.getDeviceList().values()) {
                    // We explicitly check not to claim devices that appear as InputDevices
                    // otherwise we will double count them.
                    if (!com.limelight.binding.input.driver.SteamControllerUsb.canClaimDevice(dev) &&
                            UsbDriverService.shouldClaimDevice(dev, false) &&
                            !UsbDriverService.isRecognizedInputDevice(dev)) {
                        LimeLog.info("Counting UsbDevice: "+dev.getDeviceName());
                        mask |= 1 << count++;
                    }
                }
            }
        }

        if (PreferenceConfiguration.readPreferences(context).onscreenController) {
            LimeLog.info("Counting OSC gamepad");
            mask |= 1;
        }

        LimeLog.info("Enumerated "+count+" gamepads");
        return mask;
    }

    private void releaseControllerNumber(GenericControllerContext context) {
        // If we reserved a controller number, remove that reservation
        if (context.reservedControllerNumber) {
            LimeLog.info("Controller number "+context.controllerNumber+" is now available");
            synchronized (controllerMaskLock) {
                currentControllers &= ~(1 << context.controllerNumber);
            }
        }

        // If this device sent data as a gamepad, zero the values before removing.
        // We must do this after clearing the currentControllers entry so this
        // causes the device to be removed on the server PC.
        if (context.assignedControllerNumber) {
            conn.sendControllerInput(context.controllerNumber, getActiveControllerMask(),
                    (short) 0,
                    (byte) 0, (byte) 0,
                    (short) 0, (short) 0,
                    (short) 0, (short) 0);
        }
    }

    private boolean isAssociatedJoystick(InputDevice originalDevice, InputDevice possibleAssociatedJoystick) {
        if (possibleAssociatedJoystick == null) {
            return false;
        }

        // This can't be an associated joystick if it's not a joystick
        if ((possibleAssociatedJoystick.getSources() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK) {
            return false;
        }

        // Make sure the device names *don't* match in order to prevent us from accidentally matching
        // on another of the exact same device.
        if (possibleAssociatedJoystick.getName().equals(originalDevice.getName())) {
            return false;
        }

        // Make sure the descriptor matches. This can match in cases where two of the exact same
        // input device are connected, so we perform the name check to exclude that case.
        if (!possibleAssociatedJoystick.getDescriptor().equals(originalDevice.getDescriptor())) {
            return false;
        }

        return true;
    }

    // Called before sending input but after we've determined that this
    // is definitely a controller (not a keyboard, mouse, or something else)
    private void assignControllerNumberIfNeeded(GenericControllerContext context) {
        if (context.assignedControllerNumber) {
            return;
        }

        if (context instanceof InputDeviceContext) {
            InputDeviceContext devContext = (InputDeviceContext) context;

            LimeLog.info(devContext.name+" ("+context.id+") needs a controller number assigned");
            if (!devContext.external) {
                LimeLog.info("Built-in buttons hardcoded as controller 0");
                context.controllerNumber = 0;
            }
            else if (prefConfig.multiController && devContext.hasJoystickAxes) {
                context.controllerNumber = 0;

                LimeLog.info("Reserving the next available controller number");
                synchronized (controllerMaskLock) {
                    for (short i = 0; i < MAX_GAMEPADS; i++) {
                        if ((currentControllers & (1 << i)) == 0) {
                            // Found an unused controller value
                            currentControllers |= (1 << i);

                            // Take this value out of the initial gamepad set
                            initialControllers &= ~(1 << i);

                            context.controllerNumber = i;
                            context.reservedControllerNumber = true;
                            break;
                        }
                    }
                }
            }
            else if (!devContext.hasJoystickAxes) {
                // If this device doesn't have joystick axes, it may be an input device associated
                // with another joystick (like a PS4 touchpad). We'll propagate that joystick's
                // controller number to this associated device.

                context.controllerNumber = 0;

                // For the DS4 case, the associated joystick is the next device after the touchpad.
                // We'll try the opposite case too, just to be a little future-proof.
                InputDevice associatedDevice = InputDevice.getDevice(devContext.id + 1);
                if (!isAssociatedJoystick(devContext.inputDevice, associatedDevice)) {
                    associatedDevice = InputDevice.getDevice(devContext.id - 1);
                    if (!isAssociatedJoystick(devContext.inputDevice, associatedDevice)) {
                        LimeLog.info("No associated joystick device found");
                        associatedDevice = null;
                    }
                }

                if (associatedDevice != null) {
                    InputDeviceContext associatedDeviceContext = inputDeviceContexts.get(associatedDevice.getId());

                    // Create a new context for the associated device if one doesn't exist
                    if (associatedDeviceContext == null) {
                        associatedDeviceContext = createInputDeviceContextForDevice(associatedDevice);
                        inputDeviceContexts.put(associatedDevice.getId(), associatedDeviceContext);
                        refreshInputDeviceContextSnapshot();
                    }

                    // Assign a controller number for the associated device if one isn't assigned
                    if (!associatedDeviceContext.assignedControllerNumber) {
                        assignControllerNumberIfNeeded(associatedDeviceContext);
                    }

                    // Propagate the associated controller number
                    context.controllerNumber = associatedDeviceContext.controllerNumber;

                    LimeLog.info("Propagated controller number from "+associatedDeviceContext.name);
                }
            }
            else {
                LimeLog.info("Not reserving a controller number");
                context.controllerNumber = 0;
            }

            // If the gamepad doesn't have motion sensors, use the on-device sensors as a fallback for player 1
            if (prefConfig.gamepadMotionSensorsFallbackToDevice && context.controllerNumber == 0 && devContext.sensorManager == null) {
                devContext.sensorManager = deviceSensorManager;
            }
        }
        else {
            if (prefConfig.multiController) {
                context.controllerNumber = 0;

                LimeLog.info("Reserving the next available controller number");
                synchronized (controllerMaskLock) {
                    for (short i = 0; i < MAX_GAMEPADS; i++) {
                        if ((currentControllers & (1 << i)) == 0) {
                            // Found an unused controller value
                            currentControllers |= (1 << i);

                            // Take this value out of the initial gamepad set
                            initialControllers &= ~(1 << i);

                            context.controllerNumber = i;
                            context.reservedControllerNumber = true;
                            break;
                        }
                    }
                }
            }
            else {
                LimeLog.info("Not reserving a controller number");
                context.controllerNumber = 0;
            }
        }

        LimeLog.info("Assigned as controller "+context.controllerNumber);
        context.assignedControllerNumber = true;

        // Report attributes of this new controller to the host
        context.sendControllerArrival();
    }

    private UsbDeviceContext createUsbDeviceContextForDevice(AbstractController device) {
        UsbDeviceContext context = new UsbDeviceContext();

        context.id = device.getControllerId();
        context.device = device;
        context.external = true;

        context.vendorId = device.getVendorId();
        context.productId = device.getProductId();

        context.leftStickDeadzoneRadius = (float) stickDeadzone;
        context.rightStickDeadzoneRadius = (float) stickDeadzone;
        context.triggerDeadzone = 0.13f;
        applyUserTriggerDeadzone(context);

        return context;
    }

    private static boolean hasButtonUnderTouchpad(InputDevice dev, byte type) {
        // It has to have a touchpad to have a button under it
        if ((dev.getSources() & InputDevice.SOURCE_TOUCHPAD) != InputDevice.SOURCE_TOUCHPAD) {
            return false;
        }

        // Landroid/view/InputDevice;->hasButtonUnderPad()Z is blocked after O
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.O) {
            try {
                return (Boolean) dev.getClass().getMethod("hasButtonUnderPad").invoke(dev);
            } catch (NoSuchMethodException e) {
                e.printStackTrace();
            } catch (IllegalAccessException e) {
                e.printStackTrace();
            } catch (InvocationTargetException e) {
                e.printStackTrace();
            } catch (ClassCastException e) {
                e.printStackTrace();
            }
        }

        // We can't use the platform API, so we'll have to just guess based on the gamepad type.
        // If this is a PlayStation controller with a touchpad, we know it has a clickpad.
        return type == MoonBridge.LI_CTYPE_PS;
    }

    private static boolean isExternal(InputDevice dev) {
        // The ASUS Tinker Board inaccurately reports Bluetooth gamepads as internal,
        // causing shouldIgnoreBack() to believe it should pass through back as a
        // navigation event for any attached gamepads.
        if (Build.MODEL.equals("Tinker Board")) {
            return true;
        }

        String deviceName = dev.getName();
        if (deviceName.contains("gpio") || // This is the back button on Shield portable consoles
                deviceName.contains("joy_key") || // These are the gamepad buttons on the Archos Gamepad 2
                deviceName.contains("keypad") || // These are gamepad buttons on the XPERIA Play
                deviceName.equalsIgnoreCase("NVIDIA Corporation NVIDIA Controller v01.01") || // Gamepad on Shield Portable
                deviceName.equalsIgnoreCase("NVIDIA Corporation NVIDIA Controller v01.02") || // Gamepad on Shield Portable (?)
                deviceName.equalsIgnoreCase("GR0006") // Gamepad on Logitech G Cloud
        )
        {
            LimeLog.info(dev.getName()+" is internal by hardcoded mapping");
            return false;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Landroid/view/InputDevice;->isExternal()Z is officially public on Android Q
            return dev.isExternal();
        }
        else {
            try {
                // Landroid/view/InputDevice;->isExternal()Z is on the light graylist in Android P
                return (Boolean)dev.getClass().getMethod("isExternal").invoke(dev);
            } catch (NoSuchMethodException e) {
                e.printStackTrace();
            } catch (IllegalAccessException e) {
                e.printStackTrace();
            } catch (InvocationTargetException e) {
                e.printStackTrace();
            } catch (ClassCastException e) {
                e.printStackTrace();
            }
        }

        // Answer true if we don't know
        return true;
    }

    private boolean shouldIgnoreBack(InputDevice dev) {
        String devName = dev.getName();

        // The Serval has a Select button but the framework doesn't
        // know about that because it uses a non-standard scancode.
        if (devName.contains("Razer Serval")) {
            return true;
        }

        // Classify this device as a remote by name if it has no joystick axes
        if (!hasJoystickAxes(dev) && devName.toLowerCase().contains("remote")) {
            return true;
        }

        // Otherwise, dynamically try to determine whether we should allow this
        // back button to function for navigation.
        //
        // First, check if this is an internal device we're being called on.
        if (!isExternal(dev)) {
            InputManager im = (InputManager) activityContext.getSystemService(Context.INPUT_SERVICE);

            boolean foundInternalGamepad = false;
            boolean foundInternalSelect = false;
            for (int id : im.getInputDeviceIds()) {
                InputDevice currentDev = im.getInputDevice(id);

                // Ignore external devices
                if (currentDev == null || isExternal(currentDev)) {
                    continue;
                }

                // Note that we are explicitly NOT excluding the current device we're examining here,
                // since the other gamepad buttons may be on our current device and that's fine.
                if (currentDev.hasKeys(KeyEvent.KEYCODE_BUTTON_SELECT)[0]) {
                    foundInternalSelect = true;
                }

                // We don't check KEYCODE_BUTTON_A here, since the Shield Android TV has a
                // virtual mouse device that claims to have KEYCODE_BUTTON_A. Instead, we rely
                // on the SOURCE_GAMEPAD flag to be set on gamepad devices.
                if (hasGamepadButtons(currentDev)) {
                    foundInternalGamepad = true;
                }
            }

            // Allow the back button to function for navigation if we either:
            // a) have no internal gamepad (most phones)
            // b) have an internal gamepad but also have an internal select button (GPD XD)
            // but not:
            // c) have an internal gamepad but no internal select button (NVIDIA SHIELD Portable)
            return !foundInternalGamepad || foundInternalSelect;
        }
        else {
            // For external devices, we want to pass through the back button if the device
            // has no gamepad axes or gamepad buttons.
            return !hasJoystickAxes(dev) && !hasGamepadButtons(dev);
        }
    }

    private InputDeviceContext createInputDeviceContextForDevice(InputDevice dev) {
        InputDeviceContext context = new InputDeviceContext();
        String devName = dev.getName();

        LimeLog.info("Creating controller context for device: "+devName);
        LimeLog.info("Vendor ID: " + dev.getVendorId());
        LimeLog.info("Product ID: "+dev.getProductId());
        LimeLog.info(dev.toString());

        context.inputDevice = dev;
        context.name = devName;
        context.id = dev.getId();
        context.external = isExternal(dev);

        context.vendorId = dev.getVendorId();
        context.productId = dev.getProductId();

        // These aren't always present in the Android key layout files, so they won't show up
        // in our normal InputDevice.hasKeys() probing.
        context.hasPaddles = MoonBridge.guessControllerHasPaddles(context.vendorId, context.productId);
        context.hasShare = MoonBridge.guessControllerHasShareButton(context.vendorId, context.productId);

        // Try to use the InputDevice's associated vibrators first
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && hasQuadAmplitudeControlledRumbleVibrators(dev.getVibratorManager())) {
            context.vibratorManager = dev.getVibratorManager();
            context.quadVibrators = true;
        }
        else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && hasDualAmplitudeControlledRumbleVibrators(dev.getVibratorManager())) {
            context.vibratorManager = dev.getVibratorManager();
            context.quadVibrators = false;
        }
        else if (dev.getVibrator().hasVibrator()) {
            context.vibrator = dev.getVibrator();
        }
        else if (!context.external) {
            // If this is an internal controller, try to use the device's vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && hasQuadAmplitudeControlledRumbleVibrators(deviceVibratorManager)) {
                context.vibratorManager = deviceVibratorManager;
                context.quadVibrators = true;
            }
            else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && hasDualAmplitudeControlledRumbleVibrators(deviceVibratorManager)) {
                context.vibratorManager = deviceVibratorManager;
                context.quadVibrators = false;
            }
            else if (deviceVibrator.hasVibrator()) {
                context.vibrator = deviceVibrator;
            }
        }

        // On Android 12, we can try to use the InputDevice's sensors. This may not work if the
        // Linux kernel version doesn't have motion sensor support, which is common for third-party
        // gamepads.
        //
        // Android 12 has a bug that causes InputDeviceSensorManager to cause a NPE on a background
        // thread due to bad error checking in InputListener callbacks. InputDeviceSensorManager is
        // created upon the first call to InputDevice.getSensorManager(), so we avoid calling this
        // on Android 12 unless we have a gamepad that could plausibly have motion sensors.
        // https://cs.android.com/android/_/android/platform/frameworks/base/+/8970010a5e9f3dc5c069f56b4147552accfcbbeb
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || context.vendorId == 0x054c || context.vendorId == 0x057e) && // Sony or Nintendo
                    prefConfig.gamepadMotionSensors) {
                if (dev.getSensorManager().getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null || dev.getSensorManager().getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null) {
                    context.sensorManager = dev.getSensorManager();
                }
            }
        }

        // Check if this device has a usable RGB LED and cache that result
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            for (Light light : dev.getLightsManager().getLights()) {
                if (light.hasRgbControl()) {
                    context.hasRgbLed = true;
                    break;
                }
            }

            // Light.hasRgbControl() was totally broken prior to Android 14.
            // It always returned true because LIGHT_CAPABILITY_RGB was defined as 0,
            // so we will just guess RGB is supported if it's a PlayStation controller.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE && context.vendorId != 0x054c) {
                context.hasRgbLed = false;
            }
        }

        // Detect if the gamepad has Mode and Select buttons according to the Android key layouts.
        // We do this first because other codepaths below may override these defaults.
        boolean[] buttons = dev.hasKeys(KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BACK, 0);
        context.hasMode = buttons[0];
        context.hasSelect = buttons[1] || buttons[2];

        context.touchpadXRange = dev.getMotionRange(MotionEvent.AXIS_X, InputDevice.SOURCE_TOUCHPAD);
        context.touchpadYRange = dev.getMotionRange(MotionEvent.AXIS_Y, InputDevice.SOURCE_TOUCHPAD);
        context.touchpadPressureRange = dev.getMotionRange(MotionEvent.AXIS_PRESSURE, InputDevice.SOURCE_TOUCHPAD);

        context.leftStickXAxis = MotionEvent.AXIS_X;
        context.leftStickYAxis = MotionEvent.AXIS_Y;
        if (getMotionRangeForJoystickAxis(dev, context.leftStickXAxis) != null &&
                getMotionRangeForJoystickAxis(dev, context.leftStickYAxis) != null) {
            // This is a gamepad
            hasGameController = true;
            context.hasJoystickAxes = true;
        }

        // This is hack to deal with the Nvidia Shield's modifications that causes the DS4 clickpad
        // to work as a duplicate Select button instead of a unique button we can handle separately.
        context.isDualShockStandaloneTouchpad =
                context.vendorId == 0x054c && // Sony
                devName.endsWith(" Touchpad") &&
                dev.getSources() == (InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_MOUSE);

        InputDevice.MotionRange leftTriggerRange = getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_LTRIGGER);
        InputDevice.MotionRange rightTriggerRange = getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_RTRIGGER);
        InputDevice.MotionRange brakeRange = getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_BRAKE);
        InputDevice.MotionRange gasRange = getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_GAS);
        InputDevice.MotionRange throttleRange = getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_THROTTLE);
        if (leftTriggerRange != null && rightTriggerRange != null)
        {
            // Some controllers use LTRIGGER and RTRIGGER (like Ouya)
            context.leftTriggerAxis = MotionEvent.AXIS_LTRIGGER;
            context.rightTriggerAxis = MotionEvent.AXIS_RTRIGGER;
        }
        else if (brakeRange != null && gasRange != null)
        {
            // Others use GAS and BRAKE (like Moga)
            context.leftTriggerAxis = MotionEvent.AXIS_BRAKE;
            context.rightTriggerAxis = MotionEvent.AXIS_GAS;
        }
        else if (brakeRange != null && throttleRange != null)
        {
            // Others use THROTTLE and BRAKE (like Xiaomi)
            context.leftTriggerAxis = MotionEvent.AXIS_BRAKE;
            context.rightTriggerAxis = MotionEvent.AXIS_THROTTLE;
        }
        else
        {
            InputDevice.MotionRange rxRange = getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_RX);
            InputDevice.MotionRange ryRange = getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_RY);
            if (rxRange != null && ryRange != null && devName != null) {
                if (dev.getVendorId() == 0x054c) { // Sony
                    if (dev.hasKeys(KeyEvent.KEYCODE_BUTTON_C)[0]) {
                        LimeLog.info("Detected non-standard DualShock 4 mapping");
                        context.isNonStandardDualShock4 = true;
                    } else {
                        LimeLog.info("Detected DualShock 4 (Linux standard mapping)");
                        context.usesLinuxGamepadStandardFaceButtons = true;
                    }
                }

                if (context.isNonStandardDualShock4) {
                    // The old DS4 driver uses RX and RY for triggers
                    context.leftTriggerAxis = MotionEvent.AXIS_RX;
                    context.rightTriggerAxis = MotionEvent.AXIS_RY;

                    // DS4 has Select and Mode buttons (possibly mapped non-standard)
                    context.hasSelect = true;
                    context.hasMode = true;
                }
                else {
                    // If it's not a non-standard DS4 controller, it's probably an Xbox controller or
                    // other sane controller that uses RX and RY for right stick and Z and RZ for triggers.
                    context.rightStickXAxis = MotionEvent.AXIS_RX;
                    context.rightStickYAxis = MotionEvent.AXIS_RY;

                    // While it's likely that Z and RZ are triggers, we may have digital trigger buttons
                    // instead. We must check that we actually have Z and RZ axes before assigning them.
                    if (getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_Z) != null &&
                            getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_RZ) != null) {
                        context.leftTriggerAxis = MotionEvent.AXIS_Z;
                        context.rightTriggerAxis = MotionEvent.AXIS_RZ;
                    }
                }

                // Triggers always idle negative on axes that are centered at zero
                context.triggersIdleNegative = true;
            }
        }

        if (context.rightStickXAxis == -1 && context.rightStickYAxis == -1) {
            InputDevice.MotionRange zRange = getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_Z);
            InputDevice.MotionRange rzRange = getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_RZ);

            // Most other controllers use Z and RZ for the right stick
            if (zRange != null && rzRange != null) {
                context.rightStickXAxis = MotionEvent.AXIS_Z;
                context.rightStickYAxis = MotionEvent.AXIS_RZ;
            }
            else {
                InputDevice.MotionRange rxRange = getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_RX);
                InputDevice.MotionRange ryRange = getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_RY);

                // Try RX and RY now
                if (rxRange != null && ryRange != null) {
                    context.rightStickXAxis = MotionEvent.AXIS_RX;
                    context.rightStickYAxis = MotionEvent.AXIS_RY;
                }
            }
        }

        // DualSense on hid-generic with a key layout written for hid-playstation
        if (HidGenericDualSense.matches(Build.VERSION.SDK_INT, context.vendorId, context.productId,
                leftTriggerRange != null && rightTriggerRange != null,
                leftTriggerRange != null ? leftTriggerRange.getFlat() : 0, // hid-playstation sets no flat
                dev.hasKeys(KeyEvent.KEYCODE_BUTTON_THUMBR)[0], // hid-generic has no BTN_THUMBR
                getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_Z) != null &&
                        getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_RZ) != null)) {
            LimeLog.info("Detected DualSense with hid-playstation key layout on hid-generic");
            context.isHidGenericDualSense = true;
            context.rightStickXAxis = MotionEvent.AXIS_LTRIGGER;
            context.rightStickYAxis = MotionEvent.AXIS_RTRIGGER;
            context.leftTriggerAxis = MotionEvent.AXIS_Z;
            context.rightTriggerAxis = MotionEvent.AXIS_RZ;
            context.triggersIdleNegative = true;
        }

        // Some devices have "hats" for d-pads
        InputDevice.MotionRange hatXRange = getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_HAT_X);
        InputDevice.MotionRange hatYRange = getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_HAT_Y);
        if (hatXRange != null && hatYRange != null) {
            context.hatXAxis = MotionEvent.AXIS_HAT_X;
            context.hatYAxis = MotionEvent.AXIS_HAT_Y;
        }

        if (context.leftStickXAxis != -1 && context.leftStickYAxis != -1) {
            context.leftStickDeadzoneRadius = (float) stickDeadzone;
        }

        if (context.rightStickXAxis != -1 && context.rightStickYAxis != -1) {
            context.rightStickDeadzoneRadius = (float) stickDeadzone;
        }

        if (context.leftTriggerAxis != -1 && context.rightTriggerAxis != -1) {
            InputDevice.MotionRange ltRange = getMotionRangeForJoystickAxis(dev, context.leftTriggerAxis);
            InputDevice.MotionRange rtRange = getMotionRangeForJoystickAxis(dev, context.rightTriggerAxis);

            // It's important to have a valid deadzone so controller packet batching works properly
            context.triggerDeadzone = Math.max(Math.abs(ltRange.getFlat()), Math.abs(rtRange.getFlat()));

            // For triggers without (valid) deadzones, we'll use 13% (around XInput's default)
            if (context.triggerDeadzone < 0.13f ||
                context.triggerDeadzone > 0.30f)
            {
                context.triggerDeadzone = 0.13f;
            }
        }

        // The ADT-1 controller needs a similar fixup to the ASUS Gamepad
        if (dev.getVendorId() == 0x18d1 && dev.getProductId() == 0x2c40) {
            context.backIsStart = true;
            context.modeIsSelect = true;
            context.triggerDeadzone = QUIRK_TRIGGER_DEADZONE;
            context.triggerDeadzoneQuirk = true;
            context.hasSelect = true;
            context.hasMode = false;
        }

        context.ignoreBack = shouldIgnoreBack(dev);

        if (devName != null) {
            // For the Nexus Player (and probably other ATV devices), we should
            // use the back button as start since it doesn't have a start/menu button
            // on the controller
            if (devName.contains("ASUS Gamepad")) {
                boolean[] hasStartKey = dev.hasKeys(KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU, 0);
                if (!hasStartKey[0] && !hasStartKey[1]) {
                    context.backIsStart = true;
                    context.modeIsSelect = true;
                    context.hasSelect = true;
                    context.hasMode = false;
                }

                // The ASUS Gamepad has triggers that sit far forward and are prone to false presses
                // so we increase the deadzone on them to minimize this
                context.triggerDeadzone = QUIRK_TRIGGER_DEADZONE;
                context.triggerDeadzoneQuirk = true;
            }
            // SHIELD controllers will use small stick deadzones
            else if (devName.contains("SHIELD") || devName.contains("NVIDIA Controller")) {
                // The big Nvidia button on the Shield controllers acts like a Search button. It
                // summons the Google Assistant on the Shield TV. On my Pixel 4, it seems to do
                // nothing, so we can hijack it to act like a mode button.
                if (devName.contains("NVIDIA Controller v01.03") || devName.contains("NVIDIA Controller v01.04")) {
                    context.searchIsMode = true;
                    context.hasMode = true;
                }
            }
            // The Serval has a couple of unknown buttons that are start and select. It also has
            // a back button which we want to ignore since there's already a select button.
            else if (devName.contains("Razer Serval")) {
                context.isServal = true;

                // Serval has Select and Mode buttons (possibly mapped non-standard)
                context.hasMode = true;
                context.hasSelect = true;
            }
            // The Xbox One S Bluetooth controller has some mappings that need fixing up.
            // However, Microsoft released a firmware update with no change to VID/PID
            // or device name that fixed the mappings for Android. Since there's
            // no good way to detect this, we'll use the presence of GAS/BRAKE axes
            // that were added in the latest firmware. If those are present, the only
            // required fixup is ignoring the select button.
            else if (devName.equals("Xbox Wireless Controller")) {
                if (gasRange == null) {
                    context.isNonStandardXboxBtController = true;

                    // Xbox One S has Select and Mode buttons (possibly mapped non-standard)
                    context.hasMode = true;
                    context.hasSelect = true;
                }
            }
        }

        // Thrustmaster Score A gamepad home button reports directly to android as
        // KEY_HOMEPAGE event on another event channel
        if (dev.getVendorId() == 0x044f && dev.getProductId() == 0xb328) {
            context.hasMode = false;
        }

        applyUserTriggerDeadzone(context);

        LimeLog.info("Analog stick deadzone: "+context.leftStickDeadzoneRadius+" "+context.rightStickDeadzoneRadius);
        LimeLog.info("Stick outer deadzone: "+stickOuterDeadzone);
        LimeLog.info("Trigger deadzone: "+context.triggerDeadzone+(context.triggerDeadzoneRescale ? " (set, rescaled)" : " (automatic)"));

        return context;
    }

    private InputDeviceContext getContextForEvent(InputEvent event) {
        // Don't return a context if we're stopped
        if (stopped) {
            return null;
        }
        else if (event.getDeviceId() == 0) {
            // Unknown devices use the default context
            return defaultContext;
        }
        else if (event.getDevice() == null) {
            // During device removal, sometimes we can get events after the
            // input device has been destroyed. In this case we'll see a
            // != 0 device ID but no device attached.
            return null;
        }

        // HACK for https://issuetracker.google.com/issues/163120692
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.R) {
            if (event.getDeviceId() == -1) {
                return defaultContext;
            }
        }

        // Return the existing context if it exists
        InputDeviceContext context = inputDeviceContexts.get(event.getDeviceId());
        if (context != null) {
            return context;
        }

        // Otherwise create a new context
        context = createInputDeviceContextForDevice(event.getDevice());
        inputDeviceContexts.put(event.getDeviceId(), context);
        refreshInputDeviceContextSnapshot();

        return context;
    }

    private byte maxByMagnitude(byte a, byte b) {
        int absA = Math.abs(a);
        int absB = Math.abs(b);
        if (absA > absB) {
            return a;
        }
        else {
            return b;
        }
    }

    private short maxByMagnitude(short a, short b) {
        int absA = Math.abs(a);
        int absB = Math.abs(b);
        if (absA > absB) {
            return a;
        }
        else {
            return b;
        }
    }

    private short getActiveControllerMask() {
        if (prefConfig.multiController) {
            synchronized (controllerMaskLock) {
                return (short)(currentControllers | initialControllers | (prefConfig.onscreenController ? 1 : 0));
            }
        }
        else {
            // Only Player 1 is active with multi-controller disabled
            return 1;
        }
    }

    private static boolean areBatteryCapacitiesEqual(float first, float second) {
        // With no NaNs involved, it is a simple equality comparison.
        if (!Float.isNaN(first) && !Float.isNaN(second)) {
            return first == second;
        }
        else {
            // If we have a NaN in one or both positions, compare NaN-ness instead.
            // Equality comparisons will always return false for NaN.
            return Float.isNaN(first) == Float.isNaN(second);
        }
    }

    // This must not be called on the main thread due to risk of ANRs!
    @SuppressLint("InlinedApi")
    private void sendControllerBatteryPacket(InputDeviceContext context) {
        int currentBatteryStatus;
        float currentBatteryCapacity;

        if (sceManager.isRecognizedDevice(context.inputDevice)) {
            // On the SHIELD Android TV, we can use a proprietary API to access battery/charge state.
            // We will convert it to the same form used by BatteryState to share code.
            int batteryPercentage = sceManager.getBatteryPercentage(context.inputDevice);
            if (batteryPercentage < 0) {
                currentBatteryCapacity = Float.NaN;
            }
            else {
                currentBatteryCapacity = batteryPercentage / 100.f;
            }

            SceConnectionType connectionType = sceManager.getConnectionType(context.inputDevice);
            SceChargingState chargingState = sceManager.getChargingState(context.inputDevice);

            // We can make some assumptions about charge state based on the connection type
            if (connectionType == SceConnectionType.WIRED || connectionType == SceConnectionType.BOTH) {
                if (batteryPercentage == 100) {
                    currentBatteryStatus = BatteryState.STATUS_FULL;
                }
                else if (chargingState == SceChargingState.NOT_CHARGING) {
                    currentBatteryStatus = BatteryState.STATUS_NOT_CHARGING;
                }
                else {
                    currentBatteryStatus = BatteryState.STATUS_CHARGING;
                }
            }
            else if (connectionType == SceConnectionType.WIRELESS) {
                if (chargingState == SceChargingState.CHARGING) {
                    currentBatteryStatus = BatteryState.STATUS_CHARGING;
                }
                else {
                    currentBatteryStatus = BatteryState.STATUS_DISCHARGING;
                }
            }
            else {
                // If connection type is unknown, just use the charge state
                if (batteryPercentage == 100) {
                    currentBatteryStatus = BatteryState.STATUS_FULL;
                }
                else if (chargingState == SceChargingState.NOT_CHARGING) {
                    currentBatteryStatus = BatteryState.STATUS_DISCHARGING;
                }
                else if (chargingState == SceChargingState.CHARGING) {
                    currentBatteryStatus = BatteryState.STATUS_CHARGING;
                }
                else {
                    currentBatteryStatus = BatteryState.STATUS_UNKNOWN;
                }
            }
        }
        // Use the BatteryState object introduced in Android S, if it's available and present.
        // Each query is a Binder call into the input system, so this is only done when the
        // controller arrives (see batteryStateUpdateRunnable).
        else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context.inputDevice.getBatteryState().isPresent()) {
            BatteryState batteryState = context.inputDevice.getBatteryState();
            currentBatteryStatus = batteryState.getStatus();
            currentBatteryCapacity = batteryState.getCapacity();
        }
        else {
            return;
        }

        if (currentBatteryStatus != context.lastReportedBatteryStatus ||
                !areBatteryCapacitiesEqual(currentBatteryCapacity, context.lastReportedBatteryCapacity)) {
            byte state;
            byte percentage;

            switch (currentBatteryStatus) {
                case BatteryState.STATUS_UNKNOWN:
                    state = MoonBridge.LI_BATTERY_STATE_UNKNOWN;
                    break;

                case BatteryState.STATUS_CHARGING:
                    state = MoonBridge.LI_BATTERY_STATE_CHARGING;
                    break;

                case BatteryState.STATUS_DISCHARGING:
                    state = MoonBridge.LI_BATTERY_STATE_DISCHARGING;
                    break;

                case BatteryState.STATUS_NOT_CHARGING:
                    state = MoonBridge.LI_BATTERY_STATE_NOT_CHARGING;
                    break;

                case BatteryState.STATUS_FULL:
                    state = MoonBridge.LI_BATTERY_STATE_FULL;
                    break;

                default:
                    return;
            }

            if (Float.isNaN(currentBatteryCapacity)) {
                percentage = MoonBridge.LI_BATTERY_PERCENTAGE_UNKNOWN;
            }
            else {
                percentage = (byte)(currentBatteryCapacity * 100);
            }

            conn.sendControllerBatteryEvent((byte)context.controllerNumber, state, percentage);

            context.lastReportedBatteryStatus = currentBatteryStatus;
            context.lastReportedBatteryCapacity = currentBatteryCapacity;
        }
    }

    private void sendControllerInputPacket(GenericControllerContext originalContext) {
        assignControllerNumberIfNeeded(originalContext);

        if (arrivalsPending) {
            // The context keeps its state; resendControllerArrivals() sends it after the arrival
            return;
        }

        // Take the context's controller number and fuse all inputs with the same number
        short controllerNumber = originalContext.controllerNumber;
        int inputMap = 0;
        byte leftTrigger = 0;
        byte rightTrigger = 0;
        short leftStickX = 0;
        short leftStickY = 0;
        short rightStickX = 0;
        short rightStickY = 0;

        // In order to properly handle controllers that are split into multiple devices,
        // we must aggregate all controllers with the same controller number into a single
        // device before we send it.
        // Runs on driver binder threads (Steam Controller at 250 Hz) as well as the main
        // thread: iterate the snapshot, never the SparseArray.
        for (GenericControllerContext context : inputDeviceContextSnapshot) {
            if (context.assignedControllerNumber &&
                    context.controllerNumber == controllerNumber &&
                    context.mouseEmulationActive == originalContext.mouseEmulationActive) {
                inputMap |= context.inputMap;
                leftTrigger |= maxByMagnitude(leftTrigger, context.leftTrigger);
                rightTrigger |= maxByMagnitude(rightTrigger, context.rightTrigger);
                leftStickX |= maxByMagnitude(leftStickX, context.leftStickX);
                leftStickY |= maxByMagnitude(leftStickY, context.leftStickY);
                rightStickX |= maxByMagnitude(rightStickX, context.rightStickX);
                rightStickY |= maxByMagnitude(rightStickY, context.rightStickY);
            }
        }
        for (GenericControllerContext context : usbDeviceContexts.values()) {
            if (context.assignedControllerNumber &&
                    context.controllerNumber == controllerNumber &&
                    context.mouseEmulationActive == originalContext.mouseEmulationActive) {
                inputMap |= context.inputMap;
                leftTrigger |= maxByMagnitude(leftTrigger, context.leftTrigger);
                rightTrigger |= maxByMagnitude(rightTrigger, context.rightTrigger);
                leftStickX |= maxByMagnitude(leftStickX, context.leftStickX);
                leftStickY |= maxByMagnitude(leftStickY, context.leftStickY);
                rightStickX |= maxByMagnitude(rightStickX, context.rightStickX);
                rightStickY |= maxByMagnitude(rightStickY, context.rightStickY);
            }
        }
        if (defaultContext.controllerNumber == controllerNumber) {
            inputMap |= defaultContext.inputMap;
            leftTrigger |= maxByMagnitude(leftTrigger, defaultContext.leftTrigger);
            rightTrigger |= maxByMagnitude(rightTrigger, defaultContext.rightTrigger);
            leftStickX |= maxByMagnitude(leftStickX, defaultContext.leftStickX);
            leftStickY |= maxByMagnitude(leftStickY, defaultContext.leftStickY);
            rightStickX |= maxByMagnitude(rightStickX, defaultContext.rightStickX);
            rightStickY |= maxByMagnitude(rightStickY, defaultContext.rightStickY);
        }

        if (originalContext.mouseEmulationActive) {
            int changedMask = inputMap ^  originalContext.mouseEmulationLastInputMap;

            boolean aDown = (inputMap & ControllerPacket.A_FLAG) != 0;
            boolean bDown = (inputMap & ControllerPacket.B_FLAG) != 0;

            originalContext.mouseEmulationLastInputMap = inputMap;

            if ((changedMask & ControllerPacket.A_FLAG) != 0) {
                if (aDown) {
                    conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_LEFT);
                }
                else {
                    conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_LEFT);
                }
            }
            if ((changedMask & ControllerPacket.B_FLAG) != 0) {
                if (bDown) {
                    conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_RIGHT);
                }
                else {
                    conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_RIGHT);
                }
            }
            if ((changedMask & ControllerPacket.UP_FLAG) != 0) {
                if ((inputMap & ControllerPacket.UP_FLAG) != 0) {
                    conn.sendMouseScroll((byte) 1);
                }
            }
            if ((changedMask & ControllerPacket.DOWN_FLAG) != 0) {
                if ((inputMap & ControllerPacket.DOWN_FLAG) != 0) {
                    conn.sendMouseScroll((byte) -1);
                }
            }
            if ((changedMask & ControllerPacket.RIGHT_FLAG) != 0) {
                if ((inputMap & ControllerPacket.RIGHT_FLAG) != 0) {
                    conn.sendMouseHScroll((byte) 1);
                }
            }
            if ((changedMask & ControllerPacket.LEFT_FLAG) != 0) {
                if ((inputMap & ControllerPacket.LEFT_FLAG) != 0) {
                    conn.sendMouseHScroll((byte) -1);
                }
            }

            conn.sendControllerInput(controllerNumber, getActiveControllerMask(),
                    (short)0, (byte)0, (byte)0, (short)0, (short)0, (short)0, (short)0);
        }
        else {
            conn.sendControllerInput(controllerNumber, getActiveControllerMask(),
                    inputMap,
                    leftTrigger, rightTrigger,
                    leftStickX, leftStickY,
                    rightStickX, rightStickY);
        }
    }

    private final int REMAP_IGNORE = -1;
    private final int REMAP_CONSUME = -2;

    // Return a valid keycode, -2 to consume, or -1 to not consume the event
    // Device MAY BE NULL
    private int handleRemapping(InputDeviceContext context, KeyEvent event) {
        // Don't capture the back button if configured
        if (context.ignoreBack) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                return REMAP_IGNORE;
            }
        }

        // If we know this gamepad has a share button and receive an unmapped
        // KEY_RECORD event, report that as a share button press.
        if (context.hasShare) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_UNKNOWN &&
                    event.getScanCode() == 167) {
                return KeyEvent.KEYCODE_MEDIA_RECORD;
            }
        }

        // The Shield's key layout files map the DualShock 4 clickpad button to
        // BUTTON_SELECT instead of something sane like BUTTON_1 as the standard AOSP
        // mapping does. If we get a button from a Sony device reported as BUTTON_SELECT
        // that matches the keycode used by hid-sony for the clickpad or it's from the
        // separate touchpad input device, remap it to BUTTON_1 to match the current AOSP
        // layout and trigger our touchpad button logic.
        if (context.vendorId == 0x054c &&
                event.getKeyCode() == KeyEvent.KEYCODE_BUTTON_SELECT &&
                (event.getScanCode() == 317 || context.isDualShockStandaloneTouchpad)) {
            return KeyEvent.KEYCODE_BUTTON_1;
        }

        if (context.isHidGenericDualSense) {
            int remapped = HidGenericDualSense.keyCodeForScanCode(event.getScanCode());
            if (remapped != -1) {
                return remapped;
            }
        }

        // Override mode button for 8BitDo controllers
        if (context.vendorId == 0x2dc8 && event.getScanCode() == 306) {
            return KeyEvent.KEYCODE_BUTTON_MODE;
        }

        // This mapping was adding in Android 10, then changed based on
        // kernel changes (adding hid-nintendo) in Android 11. If we're
        // on anything newer than Pie, just use the built-in mapping.
        if ((context.vendorId == 0x057e && context.productId == 0x2009 && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) || // Switch Pro controller
                (context.vendorId == 0x0f0d && context.productId == 0x00c1)) { // HORIPAD for Switch
            switch (event.getScanCode()) {
                case 0x130:
                    return KeyEvent.KEYCODE_BUTTON_A;
                case 0x131:
                    return KeyEvent.KEYCODE_BUTTON_B;
                case 0x132:
                    return KeyEvent.KEYCODE_BUTTON_X;
                case 0x133:
                    return KeyEvent.KEYCODE_BUTTON_Y;
                case 0x134:
                    return KeyEvent.KEYCODE_BUTTON_L1;
                case 0x135:
                    return KeyEvent.KEYCODE_BUTTON_R1;
                case 0x136:
                    return KeyEvent.KEYCODE_BUTTON_L2;
                case 0x137:
                    return KeyEvent.KEYCODE_BUTTON_R2;
                case 0x138:
                    return KeyEvent.KEYCODE_BUTTON_SELECT;
                case 0x139:
                    return KeyEvent.KEYCODE_BUTTON_START;
                case 0x13A:
                    return KeyEvent.KEYCODE_BUTTON_THUMBL;
                case 0x13B:
                    return KeyEvent.KEYCODE_BUTTON_THUMBR;
                case 0x13D:
                    return KeyEvent.KEYCODE_BUTTON_MODE;
            }
        }

        if (context.usesLinuxGamepadStandardFaceButtons) {
            // Android's Generic.kl swaps BTN_NORTH and BTN_WEST
            switch (event.getScanCode()) {
                case 304:
                    return KeyEvent.KEYCODE_BUTTON_A;
                case 305:
                    return KeyEvent.KEYCODE_BUTTON_B;
                case 307:
                    return KeyEvent.KEYCODE_BUTTON_Y;
                case 308:
                    return KeyEvent.KEYCODE_BUTTON_X;
            }
        }

        if (context.isNonStandardDualShock4) {
            switch (event.getScanCode()) {
                case 304:
                    return KeyEvent.KEYCODE_BUTTON_X;
                case 305:
                    return KeyEvent.KEYCODE_BUTTON_A;
                case 306:
                    return KeyEvent.KEYCODE_BUTTON_B;
                case 307:
                    return KeyEvent.KEYCODE_BUTTON_Y;
                case 308:
                    return KeyEvent.KEYCODE_BUTTON_L1;
                case 309:
                    return KeyEvent.KEYCODE_BUTTON_R1;
                /*
                **** Using analog triggers instead ****
                case 310:
                    return KeyEvent.KEYCODE_BUTTON_L2;
                case 311:
                    return KeyEvent.KEYCODE_BUTTON_R2;
                */
                case 312:
                    return KeyEvent.KEYCODE_BUTTON_SELECT;
                case 313:
                    return KeyEvent.KEYCODE_BUTTON_START;
                case 314:
                    return KeyEvent.KEYCODE_BUTTON_THUMBL;
                case 315:
                    return KeyEvent.KEYCODE_BUTTON_THUMBR;
                case 316:
                    return KeyEvent.KEYCODE_BUTTON_MODE;
                default:
                    return REMAP_CONSUME;
            }
        }
        // If this is a Serval controller sending an unknown key code, it's probably
        // the start and select buttons
        else if (context.isServal && event.getKeyCode() == KeyEvent.KEYCODE_UNKNOWN) {
            switch (event.getScanCode())  {
                case 314:
                    return KeyEvent.KEYCODE_BUTTON_SELECT;
                case 315:
                    return KeyEvent.KEYCODE_BUTTON_START;
            }
        }
        else if (context.isNonStandardXboxBtController) {
            switch (event.getScanCode()) {
                case 306:
                    return KeyEvent.KEYCODE_BUTTON_X;
                case 307:
                    return KeyEvent.KEYCODE_BUTTON_Y;
                case 308:
                    return KeyEvent.KEYCODE_BUTTON_L1;
                case 309:
                    return KeyEvent.KEYCODE_BUTTON_R1;
                case 310:
                    return KeyEvent.KEYCODE_BUTTON_SELECT;
                case 311:
                    return KeyEvent.KEYCODE_BUTTON_START;
                case 312:
                    return KeyEvent.KEYCODE_BUTTON_THUMBL;
                case 313:
                    return KeyEvent.KEYCODE_BUTTON_THUMBR;
                case 139:
                    return KeyEvent.KEYCODE_BUTTON_MODE;
                default:
                    // Other buttons are mapped correctly
            }

            // The Xbox button is sent as MENU
            if (event.getKeyCode() == KeyEvent.KEYCODE_MENU) {
                return KeyEvent.KEYCODE_BUTTON_MODE;
            }
        }
        else if (context.vendorId == 0x0b05 && // ASUS
                     (context.productId == 0x7900 || // Kunai - USB
                      context.productId == 0x7902)) // Kunai - Bluetooth
        {
            // ROG Kunai has special M1-M4 buttons that are accessible via the
            // joycon-style detachable controllers that we should map to Start
            // and Select.
            switch (event.getScanCode()) {
                case 264:
                case 266:
                    return KeyEvent.KEYCODE_BUTTON_START;

                case 265:
                case 267:
                    return KeyEvent.KEYCODE_BUTTON_SELECT;
            }
        }

        if (context.hatXAxis == -1 &&
                 context.hatYAxis == -1 &&
                 /* FIXME: There's no good way to know for sure if xpad is bound
                    to this device, so we won't use the name to validate if these
                    scancodes should be mapped to DPAD

                    context.isXboxController &&
                  */
                 event.getKeyCode() == KeyEvent.KEYCODE_UNKNOWN) {
            // If there's not a proper Xbox controller mapping, we'll translate the raw d-pad
            // scan codes into proper key codes
            switch (event.getScanCode())
            {
            case 704:
                return KeyEvent.KEYCODE_DPAD_LEFT;
            case 705:
                return KeyEvent.KEYCODE_DPAD_RIGHT;
            case 706:
                return KeyEvent.KEYCODE_DPAD_UP;
            case 707:
                return KeyEvent.KEYCODE_DPAD_DOWN;
            }
        }

        // Past here we can fixup the keycode and potentially trigger
        // another special case so we need to remember what keycode we're using
        int keyCode = event.getKeyCode();

        // This is a hack for (at least) the "Tablet Remote" app
        // which sends BACK with META_ALT_ON instead of KEYCODE_BUTTON_B
        if (keyCode == KeyEvent.KEYCODE_BACK &&
                !event.hasNoModifiers() &&
                (event.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) != 0)
        {
            keyCode = KeyEvent.KEYCODE_BUTTON_B;
        }

        if (keyCode == KeyEvent.KEYCODE_BUTTON_START ||
                keyCode == KeyEvent.KEYCODE_MENU) {
            // Ensure that we never use back as start if we have a real start
            context.backIsStart = false;
        }
        else if (keyCode == KeyEvent.KEYCODE_BUTTON_SELECT) {
            // Don't use mode as select if we have a select
            context.modeIsSelect = false;
        }
        else if (context.backIsStart && keyCode == KeyEvent.KEYCODE_BACK) {
            // Emulate the start button with back
            return KeyEvent.KEYCODE_BUTTON_START;
        }
        else if (context.modeIsSelect && keyCode == KeyEvent.KEYCODE_BUTTON_MODE) {
            // Emulate the select button with mode
            return KeyEvent.KEYCODE_BUTTON_SELECT;
        }
        else if (context.searchIsMode && keyCode == KeyEvent.KEYCODE_SEARCH) {
            // Emulate the mode button with search
            return KeyEvent.KEYCODE_BUTTON_MODE;
        }

        return keyCode;
    }

    private int handleFlipFaceButtons(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A:
                return KeyEvent.KEYCODE_BUTTON_B;
            case KeyEvent.KEYCODE_BUTTON_B:
                return KeyEvent.KEYCODE_BUTTON_A;
            case KeyEvent.KEYCODE_BUTTON_X:
                return KeyEvent.KEYCODE_BUTTON_Y;
            case KeyEvent.KEYCODE_BUTTON_Y:
                return KeyEvent.KEYCODE_BUTTON_X;
            default:
                return keyCode;
        }
    }

    private Vector2d populateCachedVector(float x, float y) {
        // Reinitialize our cached Vector2d object
        inputVector.initialize(x, y);
        return inputVector;
    }

    static double innerStickRadius(int percentage) {
        return Math.max(0, percentage) / 100.0;
    }

    private void handleDeadZone(Vector2d stickVector, float deadzoneRadius) {
        if (stickVector.getMagnitude() <= deadzoneRadius) {
            // Deadzone
            stickVector.initialize(0, 0);
        }

        // We're not normalizing here because we let the computer handle the deadzones.
        // Normalizing can make the deadzones larger than they should be after the computer also
        // evaluates the deadzone.

        applyStickOuterDeadzone(stickVector, stickOuterDeadzone);
    }

    // Pads whose triggers sit far forward and false-press (ASUS Gamepad, ADT-1) never go below this
    static final float QUIRK_TRIGGER_DEADZONE = 0.30f;
    static final int MAX_STICK_OUTER_DEADZONE_PERCENT = 50;
    static final int MAX_TRIGGER_DEADZONE_PERCENT = 30;

    // Port: RamazanKara/nightjar@1e6fb4d27 "Trigger dead zone". Automatic (the default) keeps the
    // device's own trigger dead zone. A set value replaces it (quirk pads keep at least 30%) and
    // stretches the travel above it, so a full pull still sends full (same rule as Qt and iOS).
    private void applyUserTriggerDeadzone(GenericControllerContext context) {
        if (userTriggerDeadzone < 0) {
            return;
        }
        context.triggerDeadzone = context.triggerDeadzoneQuirk ?
                Math.max(userTriggerDeadzone, QUIRK_TRIGGER_DEADZONE) : userTriggerDeadzone;
        context.triggerDeadzoneRescale = true;
    }

    static float applyTriggerDeadzone(float value, float deadzone, boolean rescale) {
        if (value <= deadzone) {
            return 0;
        }
        if (!rescale) {
            return value;
        }
        return Math.min(1f, (value - deadzone) / (1f - deadzone));
    }

    // Port: RamazanKara/nightjar@70fae2398 "Stick outer dead zone" (0 = off). Below full travel a
    // stick's deflection is divided by (1 - outer), capped at full, so (1 - outer) of the travel
    // already sends full deflection; the direction is kept. Input at or beyond full travel (square
    // gate corners) is left as is. Applied after the inner dead zone, same rule as Qt and iOS.
    static void applyStickOuterDeadzone(Vector2d stickVector, float outer) {
        if (outer <= 0) {
            return;
        }
        outer = Math.min(outer, MAX_STICK_OUTER_DEADZONE_PERCENT / 100f);
        double magnitude = stickVector.getMagnitude();
        if (magnitude <= 0 || magnitude >= 1) {
            return;
        }
        double target = Math.min(1.0, magnitude / (1.0 - outer));
        stickVector.scalarMultiply(target / magnitude);
    }

    private void handleAxisSet(InputDeviceContext context, float lsX, float lsY, float rsX,
                               float rsY, float lt, float rt, float hatX, float hatY) {

        if (context.leftStickXAxis != -1 && context.leftStickYAxis != -1) {
            Vector2d leftStickVector = populateCachedVector(lsX, lsY);

            handleDeadZone(leftStickVector, context.leftStickDeadzoneRadius);

            context.leftStickX = (short) (leftStickVector.getX() * 0x7FFE);
            context.leftStickY = (short) (-leftStickVector.getY() * 0x7FFE);
        }

        if (context.rightStickXAxis != -1 && context.rightStickYAxis != -1) {
            Vector2d rightStickVector = populateCachedVector(rsX, rsY);

            handleDeadZone(rightStickVector, context.rightStickDeadzoneRadius);

            context.rightStickX = (short) (rightStickVector.getX() * 0x7FFE);
            context.rightStickY = (short) (-rightStickVector.getY() * 0x7FFE);
        }

        if (context.leftTriggerAxis != -1 && context.rightTriggerAxis != -1) {
            // Android sends an initial 0 value for trigger axes even if the trigger
            // should be negative when idle. After the first touch, the axes will go back
            // to normal behavior, so ignore triggersIdleNegative for each trigger until
            // first touch.
            if (lt != 0) {
                context.leftTriggerAxisUsed = true;
            }
            if (rt != 0) {
                context.rightTriggerAxisUsed = true;
            }
            if (context.triggersIdleNegative) {
                if (context.leftTriggerAxisUsed) {
                    lt = (lt + 1) / 2;
                }
                if (context.rightTriggerAxisUsed) {
                    rt = (rt + 1) / 2;
                }
            }

            lt = applyTriggerDeadzone(lt, context.triggerDeadzone, context.triggerDeadzoneRescale);
            rt = applyTriggerDeadzone(rt, context.triggerDeadzone, context.triggerDeadzoneRescale);

            context.leftTrigger = (byte)(lt * 0xFF);
            context.rightTrigger = (byte)(rt * 0xFF);
        }

        if (context.hatXAxis != -1 && context.hatYAxis != -1) {
            context.inputMap &= ~(ControllerPacket.LEFT_FLAG | ControllerPacket.RIGHT_FLAG);
            if (hatX < -0.5) {
                context.inputMap |= ControllerPacket.LEFT_FLAG;
                context.hatXAxisUsed = true;
            }
            else if (hatX > 0.5) {
                context.inputMap |= ControllerPacket.RIGHT_FLAG;
                context.hatXAxisUsed = true;
            }

            context.inputMap &= ~(ControllerPacket.UP_FLAG | ControllerPacket.DOWN_FLAG);
            if (hatY < -0.5) {
                context.inputMap |= ControllerPacket.UP_FLAG;
                context.hatYAxisUsed = true;
            }
            else if (hatY > 0.5) {
                context.inputMap |= ControllerPacket.DOWN_FLAG;
                context.hatYAxisUsed = true;
            }
        }

        sendControllerInputPacket(context);
    }

    // Normalize the given raw float value into a 0.0-1.0f range
    private float normalizeRawValueWithRange(float value, InputDevice.MotionRange range) {
        value = Math.max(value, range.getMin());
        value = Math.min(value, range.getMax());

        value -= range.getMin();

        return value / range.getRange();
    }

    static int updateTouchpadPointers(int activePointers, byte touchType, int pointerId, int sendResult) {
        // Only track events successfully queued for the host. A failed release can be retried.
        if (sendResult != 0) {
            return activePointers;
        }
        switch (touchType) {
            case MoonBridge.LI_TOUCH_EVENT_DOWN:
                return activePointers | (1 << pointerId);
            case MoonBridge.LI_TOUCH_EVENT_UP:
            case MoonBridge.LI_TOUCH_EVENT_CANCEL:
                return activePointers & ~(1 << pointerId);
            case MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL:
                return 0;
            default:
                return activePointers;
        }
    }

    private boolean sendSystemTouchpadEvent(InputDeviceContext context, byte touchType, int pointerId,
                                            float x, float y, float pressure) {
        int result = conn.sendControllerTouchEvent((byte) context.controllerNumber, touchType,
                pointerId, x, y, pressure);
        context.activeTouchpadPointers = updateTouchpadPointers(
                context.activeTouchpadPointers, touchType, pointerId, result);
        return result != MoonBridge.LI_ERR_UNSUPPORTED;
    }

    private boolean cancelSystemTouchpadContacts(InputDeviceContext context) {
        return context.activeTouchpadPointers != 0 &&
                sendSystemTouchpadEvent(context, MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0, 0, 0, 0);
    }

    private boolean releaseSystemTouchpad(InputDeviceContext context) {
        boolean handled = cancelSystemTouchpadContacts(context);
        if ((context.inputMap & ControllerPacket.TOUCHPAD_FLAG) != 0 &&
                (context.emulatingButtonFlags & EMULATING_TOUCHPAD) == 0) {
            context.inputMap &= ~ControllerPacket.TOUCHPAD_FLAG;
            sendControllerInputPacket(context);
            handled = true;
        }
        return handled;
    }

    public void releaseSystemTouchpads() {
        if (stopped) {
            return;
        }
        for (int i = 0; i < inputDeviceContexts.size(); i++) {
            releaseSystemTouchpad(inputDeviceContexts.valueAt(i));
        }
    }

    private boolean sendTouchpadEventForPointer(InputDeviceContext context, MotionEvent event, byte touchType, int pointerIndex) {
        float normalizedX = normalizeRawValueWithRange(event.getX(pointerIndex), context.touchpadXRange);
        float normalizedY = normalizeRawValueWithRange(event.getY(pointerIndex), context.touchpadYRange);
        float normalizedPressure = context.touchpadPressureRange != null ?
                normalizeRawValueWithRange(event.getPressure(pointerIndex), context.touchpadPressureRange)
                : 0;

        return sendSystemTouchpadEvent(context, touchType, event.getPointerId(pointerIndex),
                normalizedX, normalizedY, normalizedPressure);
    }

    static boolean canStartGamepadFromTouchpad(int source, int action, boolean touchpadAsMouse) {
        // A physical click still belongs to the gamepad when swipes control the mouse.
        return source == InputDevice.SOURCE_TOUCHPAD &&
                (action == MotionEvent.ACTION_BUTTON_PRESS ||
                        (action == MotionEvent.ACTION_DOWN && !touchpadAsMouse));
    }

    public boolean tryHandleTouchpadEvent(MotionEvent event) {
        if (stopped) {
            return false;
        }
        // Bail if this is not a touchpad or mouse event
        if (event.getSource() != InputDevice.SOURCE_TOUCHPAD &&
                event.getSource() != InputDevice.SOURCE_MOUSE) {
            return false;
        }

        // A touch can precede the first button or stick event. Only create a new
        // controller for a confirmed gamepad, never for a standalone trackpad.
        InputDeviceContext context = inputDeviceContexts.get(event.getDeviceId());
        if (context == null && canStartGamepadFromTouchpad(event.getSource(), event.getActionMasked(),
                prefConfig.gamepadTouchpadAsMouse) && event.getDevice() != null &&
                hasGamepadButtons(event.getDevice()) && hasJoystickAxes(event.getDevice())) {
            context = getContextForEvent(event);
        }
        if (context == null) {
            return false;
        }

        // When we're working with a mouse source instead of a touchpad, we're quite limited in
        // what useful input we can provide via the controller API. The ABS_X/ABS_Y values are
        // screen coordinates rather than touchpad coordinates. For now, we will just support
        // the clickpad button and nothing else.
        if (event.getSource() == InputDevice.SOURCE_MOUSE) {
            // Unlike the touchpad where down and up refer to individual touches on the touchpad,
            // down and up on a mouse indicates the state of the left mouse button.
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    context.inputMap |= ControllerPacket.TOUCHPAD_FLAG;
                    sendControllerInputPacket(context);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    context.inputMap &= ~ControllerPacket.TOUCHPAD_FLAG;
                    sendControllerInputPacket(context);
                    break;
                default:
                    break;
            }

            return !prefConfig.gamepadTouchpadAsMouse;
        }

        byte touchType;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                touchType = MoonBridge.LI_TOUCH_EVENT_DOWN;
                break;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                if ((event.getFlags() & MotionEvent.FLAG_CANCELED) != 0) {
                    touchType = MoonBridge.LI_TOUCH_EVENT_CANCEL;
                }
                else {
                    touchType = MoonBridge.LI_TOUCH_EVENT_UP;
                }
                break;

            case MotionEvent.ACTION_MOVE:
                touchType = MoonBridge.LI_TOUCH_EVENT_MOVE;
                break;

            case MotionEvent.ACTION_CANCEL:
                // The click may be held even when swipes are routed to the mouse.
                return releaseSystemTouchpad(context) && !prefConfig.gamepadTouchpadAsMouse;

            case MotionEvent.ACTION_BUTTON_PRESS:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && event.getActionButton() == MotionEvent.BUTTON_PRIMARY) {
                    context.inputMap |= ControllerPacket.TOUCHPAD_FLAG;
                    sendControllerInputPacket(context);
                    return !prefConfig.gamepadTouchpadAsMouse; // Report as unhandled event to trigger mouse handling
                }
                return false;

            case MotionEvent.ACTION_BUTTON_RELEASE:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && event.getActionButton() == MotionEvent.BUTTON_PRIMARY) {
                    context.inputMap &= ~ControllerPacket.TOUCHPAD_FLAG;
                    sendControllerInputPacket(context);
                    return !prefConfig.gamepadTouchpadAsMouse; // Report as unhandled event to trigger mouse handling
                }
                return false;

            default:
                return false;
        }

        // Bail if the user wants gamepad touchpads to control the mouse
        //
        // NB: We do this after processing ACTION_BUTTON_PRESS and ACTION_BUTTON_RELEASE
        // because we want to still send the touchpad button via the gamepad even when
        // configured to use the touchpad for mouse control.
        if (prefConfig.gamepadTouchpadAsMouse) {
            return false;
        }

        // If we don't have X and Y ranges, we can't process this event
        if (context.touchpadXRange == null || context.touchpadYRange == null) {
            return false;
        }

        // Touch packets bypass sendControllerInputPacket(), which normally assigns
        // the player slot and announces the controller before sending input.
        assignControllerNumberIfNeeded(context);

        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            // Move events may impact all active pointers
            for (int i = 0; i < event.getPointerCount(); i++) {
                if (!sendTouchpadEventForPointer(context, event, touchType, i)) {
                    // Controller touch events are not supported by the host
                    return false;
                }
            }
            return true;
        }
        else {
            // Down and Up events impact the action index pointer
            return sendTouchpadEventForPointer(context, event, touchType, event.getActionIndex());
        }
    }

    public boolean handleMotionEvent(MotionEvent event) {
        InputDeviceContext context = getContextForEvent(event);
        if (context == null) {
            return true;
        }

        float lsX = 0, lsY = 0, rsX = 0, rsY = 0, rt = 0, lt = 0, hatX = 0, hatY = 0;

        // We purposefully ignore the historical values in the motion event as it makes
        // the controller feel sluggish for some users.

        if (context.leftStickXAxis != -1 && context.leftStickYAxis != -1) {
            lsX = event.getAxisValue(context.leftStickXAxis);
            lsY = event.getAxisValue(context.leftStickYAxis);
        }

        if (context.rightStickXAxis != -1 && context.rightStickYAxis != -1) {
            rsX = event.getAxisValue(context.rightStickXAxis);
            rsY = event.getAxisValue(context.rightStickYAxis);

            if (context.isHidGenericDualSense) {
                // These trigger axes read 0 until first reported, but the stick rests at 0.5
                if (rsX != 0) {
                    context.rightStickXAxisUsed = true;
                }
                if (rsY != 0) {
                    context.rightStickYAxisUsed = true;
                }
                rsX = HidGenericDualSense.stickValue(rsX, context.rightStickXAxisUsed);
                rsY = HidGenericDualSense.stickValue(rsY, context.rightStickYAxisUsed);
            }
        }

        if (context.leftTriggerAxis != -1 && context.rightTriggerAxis != -1) {
            lt = event.getAxisValue(context.leftTriggerAxis);
            rt = event.getAxisValue(context.rightTriggerAxis);
        }

        if (context.hatXAxis != -1 && context.hatYAxis != -1) {
            hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X);
            hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
        }

        handleAxisSet(context, lsX, lsY, rsX, rsY, lt, rt, hatX, hatY);

        return true;
    }

    private Vector2d convertRawStickAxisToPixelMovement(short stickX, short stickY) {
        Vector2d vector = new Vector2d();
        vector.initialize(stickX, stickY);
        vector.scalarMultiply(1 / 32766.0f);
        vector.scalarMultiply(4);
        if (vector.getMagnitude() > 0) {
            // Move faster as the stick is pressed further from center
            vector.scalarMultiply(Math.pow(vector.getMagnitude(), 2));
        }
        return vector;
    }

    private void sendEmulatedMouseMove(short x, short y) {
        Vector2d vector = convertRawStickAxisToPixelMovement(x, y);
        if (vector.getMagnitude() >= 1) {
            conn.sendMouseMove((short)vector.getX(), (short)-vector.getY());
        }
    }

    private void sendEmulatedMouseScroll(short x, short y) {
        Vector2d vector = convertRawStickAxisToPixelMovement(x, y);
        if (vector.getMagnitude() >= 1) {
            conn.sendMouseHighResScroll((short)vector.getY());
            conn.sendMouseHighResHScroll((short)vector.getX());
        }
    }

    @TargetApi(31)
    private boolean hasDualAmplitudeControlledRumbleVibrators(VibratorManager vm) {
        int[] vibratorIds = vm.getVibratorIds();

        // There must be exactly 2 vibrators on this device
        if (vibratorIds.length != 2) {
            return false;
        }

        // Both vibrators must have amplitude control
        for (int vid : vibratorIds) {
            if (!vm.getVibrator(vid).hasAmplitudeControl()) {
                return false;
            }
        }

        return true;
    }

    // This must only be called if hasDualAmplitudeControlledRumbleVibrators() is true!
    @TargetApi(31)
    private void rumbleDualVibrators(VibratorManager vm, short lowFreqMotor, short highFreqMotor) {
        // Normalize motor values to 0-255 amplitudes for VibrationManager
        highFreqMotor = (short)((highFreqMotor >> 8) & 0xFF);
        lowFreqMotor = (short)((lowFreqMotor >> 8) & 0xFF);

        // If they're both zero, we can just call cancel().
        if (lowFreqMotor == 0 && highFreqMotor == 0) {
            vm.cancel();
            return;
        }

        // There's no documentation that states that vibrators for FF_RUMBLE input devices will
        // always be enumerated in this order, but it seems consistent between Xbox Series X (USB),
        // PS3 (USB), and PS4 (USB+BT) controllers on Android 12 Beta 3.
        int[] vibratorIds = vm.getVibratorIds();
        int[] vibratorAmplitudes = new int[] { highFreqMotor, lowFreqMotor };

        CombinedVibration.ParallelCombination combo = CombinedVibration.startParallel();

        for (int i = 0; i < vibratorIds.length; i++) {
            // It's illegal to create a VibrationEffect with an amplitude of 0.
            // Simply excluding that vibrator from our ParallelCombination will turn it off.
            if (vibratorAmplitudes[i] != 0) {
                combo.addVibrator(vibratorIds[i], VibrationEffect.createOneShot(60000, vibratorAmplitudes[i]));
            }
        }

        VibrationAttributes.Builder vibrationAttributes = new VibrationAttributes.Builder();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrationAttributes.setUsage(VibrationAttributes.USAGE_MEDIA);
        }

        vm.vibrate(combo.combine(), vibrationAttributes.build());
    }

    @TargetApi(31)
    private boolean hasQuadAmplitudeControlledRumbleVibrators(VibratorManager vm) {
        int[] vibratorIds = vm.getVibratorIds();

        // There must be exactly 4 vibrators on this device
        if (vibratorIds.length != 4) {
            return false;
        }

        // All vibrators must have amplitude control
        for (int vid : vibratorIds) {
            if (!vm.getVibrator(vid).hasAmplitudeControl()) {
                return false;
            }
        }

        return true;
    }

    // This must only be called if hasQuadAmplitudeControlledRumbleVibrators() is true!
    @TargetApi(31)
    private void rumbleQuadVibrators(VibratorManager vm, short lowFreqMotor, short highFreqMotor, short leftTrigger, short rightTrigger) {
        // Normalize motor values to 0-255 amplitudes for VibrationManager
        highFreqMotor = (short)((highFreqMotor >> 8) & 0xFF);
        lowFreqMotor = (short)((lowFreqMotor >> 8) & 0xFF);
        leftTrigger = (short)((leftTrigger >> 8) & 0xFF);
        rightTrigger = (short)((rightTrigger >> 8) & 0xFF);

        // If they're all zero, we can just call cancel().
        if (lowFreqMotor == 0 && highFreqMotor == 0 && leftTrigger == 0 && rightTrigger == 0) {
            vm.cancel();
            return;
        }

        // This is a guess based upon the behavior of FF_RUMBLE, but untested due to lack of Linux
        // support for trigger rumble!
        int[] vibratorIds = vm.getVibratorIds();
        int[] vibratorAmplitudes = new int[] { highFreqMotor, lowFreqMotor, leftTrigger, rightTrigger };

        CombinedVibration.ParallelCombination combo = CombinedVibration.startParallel();

        for (int i = 0; i < vibratorIds.length; i++) {
            // It's illegal to create a VibrationEffect with an amplitude of 0.
            // Simply excluding that vibrator from our ParallelCombination will turn it off.
            if (vibratorAmplitudes[i] != 0) {
                combo.addVibrator(vibratorIds[i], VibrationEffect.createOneShot(60000, vibratorAmplitudes[i]));
            }
        }

        VibrationAttributes.Builder vibrationAttributes = new VibrationAttributes.Builder();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrationAttributes.setUsage(VibrationAttributes.USAGE_MEDIA);
        }

        vm.vibrate(combo.combine(), vibrationAttributes.build());
    }

    private void rumbleSingleVibrator(Vibrator vibrator, short lowFreqMotor, short highFreqMotor) {
        // Since we can only use a single amplitude value, compute the desired amplitude
        // by taking 80% of the big motor and 33% of the small motor, then capping to 255.
        // NB: This value is now 0-255 as required by VibrationEffect.
        short lowFreqMotorMSB = (short)((lowFreqMotor >> 8) & 0xFF);
        short highFreqMotorMSB = (short)((highFreqMotor >> 8) & 0xFF);
        int simulatedAmplitude = Math.min(255, (int)((lowFreqMotorMSB * 0.80) + (highFreqMotorMSB * 0.33)));

        if (simulatedAmplitude == 0) {
            // This case is easy - just cancel the current effect and get out.
            // NB: We cannot simply check lowFreqMotor == highFreqMotor == 0
            // because our simulatedAmplitude could be 0 even though our inputs
            // are not (ex: lowFreqMotor == 0 && highFreqMotor == 1).
            vibrator.cancel();
            return;
        }

        // Attempt to use amplitude-based control if we're on Oreo and the device
        // supports amplitude-based vibration control.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (vibrator.hasAmplitudeControl()) {
                VibrationEffect effect = VibrationEffect.createOneShot(60000, simulatedAmplitude);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    VibrationAttributes vibrationAttributes = new VibrationAttributes.Builder()
                            .setUsage(VibrationAttributes.USAGE_MEDIA)
                            .build();
                    vibrator.vibrate(effect, vibrationAttributes);
                }
                else {
                    AudioAttributes audioAttributes = new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .build();
                    vibrator.vibrate(effect, audioAttributes);
                }
                return;
            }
        }

        // If we reach this point, we don't have amplitude controls available, so
        // we must emulate it by PWMing the vibration. Ick.
        long pwmPeriod = 20;
        long onTime = (long)((simulatedAmplitude / 255.0) * pwmPeriod);
        long offTime = pwmPeriod - onTime;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            VibrationAttributes vibrationAttributes = new VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_MEDIA)
                    .build();
            vibrator.vibrate(VibrationEffect.createWaveform(new long[]{0, onTime, offTime}, 0), vibrationAttributes);
        }
        else {
            AudioAttributes audioAttributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .build();
            vibrator.vibrate(new long[]{0, onTime, offTime}, 0, audioAttributes);
        }
    }

    // A fresh USB context is controller 0 until its first input assigns a number. A Steam
    // Controller must not take the host's packets for a real controller 0 meanwhile (fork.116),
    // but an Xbox pad keeps upstream behaviour: it was counted into the initial controller mask
    // as controller 0, so the host may rumble it before its first input.
    private static boolean usbContextTakesRumble(UsbDeviceContext context, short controllerNumber) {
        return context.controllerNumber == controllerNumber &&
                (context.assignedControllerNumber || context.device instanceof AbstractXboxController);
    }

    // Hosts send the same rumble state over and over. On some Android 14 builds (seen on the
    // iPlay 70 mini Ultra), InputReader::vibrate()/cancelVibrate() push onto InputReader's
    // event queue from a binder thread while the reader thread flushes that queue without
    // the lock, and a collision restarts system_server. Fewer vibrate calls means fewer
    // chances to collide, so this sends only the amplitudes that actually changed, plus a
    // refresh before the 60 second effects run out.
    private static boolean shouldSendRumble(InputDeviceContext context) {
        // The amplitudes as the vibrators see them (the top 8 bits of each motor)
        long state = (((long) (context.lowFreqMotor >> 8) & 0xFF) << 24)
                | (((context.highFreqMotor >> 8) & 0xFF) << 16)
                | (((context.leftTriggerMotor >> 8) & 0xFF) << 8)
                | ((context.rightTriggerMotor >> 8) & 0xFF);
        long now = SystemClock.uptimeMillis();

        if (state == context.lastSentRumbleState &&
                (state == 0 || now - context.lastSentRumbleTimeMs < RUMBLE_REFRESH_INTERVAL_MS)) {
            return false;
        }

        context.lastSentRumbleState = state;
        context.lastSentRumbleTimeMs = now;
        return true;
    }

    public void handleRumble(short controllerNumber, short lowFreqMotor, short highFreqMotor) {
        if (stopped) {
            return;
        }

        RumbleShaper shaper = rumbleShaper;
        if (shaper == null) {
            // Stock rumble: the host's values go straight to the controller
            dispatchRumble(controllerNumber, lowFreqMotor, highFreqMotor, lowFreqMotor, highFreqMotor);
            return;
        }

        synchronized (shaper) {
            shaper.setRaw(controllerNumber, RumbleShaper.CHANNEL_LOW, lowFreqMotor);
            shaper.setRaw(controllerNumber, RumbleShaper.CHANNEL_HIGH, highFreqMotor);
            shapedRumble(shaper, controllerNumber, true, false);
        }
    }

    // Must be called with the shaper locked, so a boost-end reissue can't interleave with host events.
    private void shapedRumble(RumbleShaper shaper, short controllerNumber, boolean motors, boolean triggers) {
        long now = SystemClock.uptimeMillis();
        if (motors) {
            short feltLow = shaper.feel(controllerNumber, RumbleShaper.CHANNEL_LOW, now);
            short feltHigh = shaper.feel(controllerNumber, RumbleShaper.CHANNEL_HIGH, now);
            // Controller rumble intensity applies to controllers, not to emulated device vibration
            dispatchRumble(controllerNumber, shaper.scale(feltLow), shaper.scale(feltHigh), feltLow, feltHigh);
        }
        if (triggers) {
            short feltLeft = shaper.feel(controllerNumber, RumbleShaper.CHANNEL_LEFT_TRIGGER, now);
            short feltRight = shaper.feel(controllerNumber, RumbleShaper.CHANNEL_RIGHT_TRIGGER, now);
            dispatchRumbleTriggers(controllerNumber, shaper.scale(feltLeft), shaper.scale(feltRight));
        }
        scheduleRumbleBoostEnd(shaper, controllerNumber, now);
    }

    // The Haptic feel's transient boost ends without a host event, so replay the held values then.
    private void scheduleRumbleBoostEnd(RumbleShaper shaper, short controllerNumber, long now) {
        if (controllerNumber < 0 || controllerNumber >= rumbleBoostTokens.length) {
            return;
        }
        Object token = rumbleBoostTokens[controllerNumber];
        backgroundThreadHandler.removeCallbacksAndMessages(token);
        long delay = shaper.nextBoostEndMs(controllerNumber, now);
        if (delay < 0) {
            return;
        }
        final boolean motors = shaper.isBoosting(controllerNumber, RumbleShaper.CHANNEL_LOW, now) ||
                shaper.isBoosting(controllerNumber, RumbleShaper.CHANNEL_HIGH, now);
        final boolean triggers = shaper.isBoosting(controllerNumber, RumbleShaper.CHANNEL_LEFT_TRIGGER, now) ||
                shaper.isBoosting(controllerNumber, RumbleShaper.CHANNEL_RIGHT_TRIGGER, now);
        // Off the main thread: USB drivers rumble with blocking transfers
        backgroundThreadHandler.postAtTime(() -> {
            if (stopped) {
                return;
            }
            synchronized (shaper) {
                shapedRumble(shaper, controllerNumber, motors, triggers);
            }
        }, token, now + delay);
    }

    /** Sends the context's current motor values to its vibrators; false if it has none. */
    private boolean rumbleMotors(InputDeviceContext deviceContext) {
        // Prefer the documented Android 12 rumble API which can handle dual vibrators on PS/Xbox controllers
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && deviceContext.vibratorManager != null) {
            if (!shouldSendRumble(deviceContext)) {
                // Already rumbling at these amplitudes
            }
            else if (deviceContext.quadVibrators) {
                rumbleQuadVibrators(deviceContext.vibratorManager,
                        deviceContext.lowFreqMotor, deviceContext.highFreqMotor,
                        deviceContext.leftTriggerMotor, deviceContext.rightTriggerMotor);
            }
            else {
                rumbleDualVibrators(deviceContext.vibratorManager,
                        deviceContext.lowFreqMotor, deviceContext.highFreqMotor);
            }
            return true;
        }
        // On Shield devices, we can use their special API to rumble Shield controllers
        else if (sceManager.rumble(deviceContext.inputDevice, deviceContext.lowFreqMotor, deviceContext.highFreqMotor)) {
            return true;
        }
        // If all else fails, we have to try the old Vibrator API
        else if (deviceContext.vibrator != null) {
            rumbleSingleVibrator(deviceContext.vibrator, deviceContext.lowFreqMotor, deviceContext.highFreqMotor);
            return true;
        }
        return false;
    }

    private void dispatchRumble(short controllerNumber, short lowFreqMotor, short highFreqMotor,
                                short fallbackLowFreqMotor, short fallbackHighFreqMotor) {
        boolean foundMatchingDevice = false;
        boolean vibrated = false;

        // Control-stream callback thread: use the snapshot (see inputDeviceContextSnapshot).
        // The pair mix applies after RumbleShaper's feel and intensity, so both halves get the
        // stronger of the motors the user would otherwise have felt; the device fallback keeps
        // the unmixed values.
        boolean joyConPair = isJoyConPair(controllerNumber);
        for (InputDeviceContext deviceContext : inputDeviceContextSnapshot) {
            if (deviceContext.controllerNumber == controllerNumber) {
                foundMatchingDevice = true;

                if ((joyConPair && JoyConRumble.isHalf(deviceContext.vendorId, deviceContext.productId))
                        || JoyConRumble.isCombined(deviceContext.vendorId, deviceContext.productId)) {
                    short both = JoyConRumble.stronger(lowFreqMotor, highFreqMotor);
                    deviceContext.lowFreqMotor = both;
                    deviceContext.highFreqMotor = both;
                } else {
                    deviceContext.lowFreqMotor = lowFreqMotor;
                    deviceContext.highFreqMotor = highFreqMotor;
                }

                // Haptic feel on a wired DualSense: the voice coils play it instead of the motors
                if (deviceContext.voiceCoilRumble) {
                    // Motor fallback under the same lock, so an output that just opened (and
                    // stopped the motors) can't be followed by a stale motor update
                    synchronized (waveformHapticsLock) {
                        if (rumbleOnVoiceCoils(deviceContext, lowFreqMotor, highFreqMotor) ||
                                rumbleMotors(deviceContext)) {
                            vibrated = true;
                        }
                    }
                }
                else if (rumbleMotors(deviceContext)) {
                    vibrated = true;
                }
            }
        }

        for (UsbDeviceContext deviceContext : usbDeviceContexts.values()) {
            if (usbContextTakesRumble(deviceContext, controllerNumber)) {
                foundMatchingDevice = vibrated = true;
                // Not while the stream is unfocused: setStreamFocus() stopped the motors.
                synchronized (driverFeedbackLock) {
                    if (!stopped && !suppressedForFocus(deviceContext)) {
                        deviceContext.device.rumble(lowFreqMotor, highFreqMotor);
                    }
                }
            }
        }

        // We may decide to rumble the device for player 1
        if (controllerNumber == 0) {
            // If we didn't find a matching device, it must be the on-screen
            // controls that triggered the rumble. Vibrate the device if
            // the user has requested that behavior.
            if (!foundMatchingDevice && prefConfig.onscreenController && !prefConfig.onlyL3R3 && prefConfig.vibrateOsc) {
                rumbleSingleVibrator(deviceVibrator, fallbackLowFreqMotor, fallbackHighFreqMotor);
            }
            else if (foundMatchingDevice && !vibrated && prefConfig.vibrateFallbackToDevice) {
                // We found a device to vibrate but it didn't have rumble support. The user
                // has requested us to vibrate the device in this case.

                // We cast the unsigned short value to a signed int before multiplying by
                // the preferred strength. The resulting value is capped at 65534 before
                // we cast it back to a short so it doesn't go above 100%.
                short lowFreqMotorAdjusted = (short)(Math.min((((fallbackLowFreqMotor & 0xffff)
                        * prefConfig.vibrateFallbackToDeviceStrength) / 100), Short.MAX_VALUE*2));
                short highFreqMotorAdjusted = (short)(Math.min((((fallbackHighFreqMotor & 0xffff)
                        * prefConfig.vibrateFallbackToDeviceStrength) / 100), Short.MAX_VALUE*2));

                rumbleSingleVibrator(deviceVibrator, lowFreqMotorAdjusted, highFreqMotorAdjusted);
            }
        }
    }

    /**
     * A left and a right Joy-Con share this controller number, so they play as one controller ({@link JoyConRumble}).
     * Runs on the control-stream and rumble-boost threads, so it reads the snapshot (see inputDeviceContextSnapshot).
     */
    private boolean isJoyConPair(short controllerNumber) {
        boolean left = false;
        boolean right = false;
        for (InputDeviceContext context : inputDeviceContextSnapshot) {
            if (!context.assignedControllerNumber || context.controllerNumber != controllerNumber) continue;
            left |= JoyConRumble.isLeft(context.vendorId, context.productId);
            right |= JoyConRumble.isRight(context.vendorId, context.productId);
        }
        return left && right;
    }

    public void handleRumbleTriggers(short controllerNumber, short leftTrigger, short rightTrigger) {
        if (stopped) {
            return;
        }

        RumbleShaper shaper = rumbleShaper;
        if (shaper == null) {
            dispatchRumbleTriggers(controllerNumber, leftTrigger, rightTrigger);
            return;
        }

        synchronized (shaper) {
            shaper.setRaw(controllerNumber, RumbleShaper.CHANNEL_LEFT_TRIGGER, leftTrigger);
            shaper.setRaw(controllerNumber, RumbleShaper.CHANNEL_RIGHT_TRIGGER, rightTrigger);
            shapedRumble(shaper, controllerNumber, false, true);
        }
    }

    private void dispatchRumbleTriggers(short controllerNumber, short leftTrigger, short rightTrigger) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            for (InputDeviceContext deviceContext : inputDeviceContextSnapshot) {
                if (deviceContext.controllerNumber == controllerNumber) {
                    deviceContext.leftTriggerMotor = leftTrigger;
                    deviceContext.rightTriggerMotor = rightTrigger;

                    if (deviceContext.quadVibrators && shouldSendRumble(deviceContext)) {
                        rumbleQuadVibrators(deviceContext.vibratorManager,
                                deviceContext.lowFreqMotor, deviceContext.highFreqMotor,
                                deviceContext.leftTriggerMotor, deviceContext.rightTriggerMotor);
                    }
                }
            }
        }

        for (UsbDeviceContext deviceContext : usbDeviceContexts.values()) {
            if (usbContextTakesRumble(deviceContext, controllerNumber)) {
                synchronized (driverFeedbackLock) {
                    if (!stopped && !suppressedForFocus(deviceContext)) {
                        deviceContext.device.rumbleTriggers(leftTrigger, rightTrigger);
                    }
                }
            }
        }
    }

    /**
     * A Steam Controller (2026) haptic output report from the host, for the driver-fed controller
     * that advertised LI_CCAP_STEAM_HAPTIC. The in-app Bluetooth and USB drivers replay it through their own transports.
     */
    public void handleSteamHaptic(short controllerNumber, byte[] report) {
        if (stopped || report == null) {
            return;
        }
        for (UsbDeviceContext deviceContext : usbDeviceContexts.values()) {
            // Unassigned contexts are controller 0 until their first input (see handleRumble).
            synchronized (driverFeedbackLock) {
                if (!stopped && deviceContext.assignedControllerNumber && deviceContext.controllerNumber == controllerNumber
                        && !suppressedForFocus(deviceContext)) {
                    deviceContext.device.steamHaptic(report);
                }
            }
        }
    }

    // Wired DualSense voice-coil haptics (host 0x5601 PCM) and speaker audio (host 0x5602 PCM),
    // both on the controller's 4-channel USB audio output. Negotiated per session by Game
    // (pref + a USB DualSense with 4-channel audio); the track opens (on the background handler)
    // on the first audible packet of either stream and closes in stop(). A failed open is not retried and leaves rumble
    // untouched.
    private final Object waveformHapticsLock = new Object();
    private volatile boolean waveformHapticsEnabled;
    private DualSenseHaptics waveformHaptics;
    private boolean waveformHapticsTried;
    // Bumped when the output is torn down, so a background open for an earlier claim is discarded
    private int waveformHapticsEpoch;
    // Speaker owner tokens (LiSendControllerSpeakerArrivalEvent): nonzero, unique per arrival
    // that advertised LI_CCAP_PS_SPEAKER_PCM, so PCM for an earlier arrival or session is dropped.
    private static final AtomicLong nextSpeakerOwner = new AtomicLong();

    public void setWaveformHapticsEnabled(boolean enabled) {
        waveformHapticsEnabled = enabled;
    }

    /**
     * Whether a DualSense arrival may advertise LI_CCAP_HAPTICS_PCM: the session negotiated it,
     * the context is a DualSense, exactly one is on USB with its 4-channel audio, and no other
     * context already claimed it (a Bluetooth DualSense alongside can't be told apart by
     * InputDevice, so only the first DualSense to arrive gets the coils).
     */
    private boolean claimWaveformHaptics(GenericControllerContext context) {
        context.advertisedHapticsPcm = false;
        if (!waveformHapticsEnabled || !DualSenseHaptics.isDualSense(context.vendorId, context.productId)) {
            return false;
        }
        for (InputDeviceContext other : inputDeviceContextSnapshot) {
            if (other != context && other.advertisedHapticsPcm) {
                return false;
            }
        }
        for (UsbDeviceContext other : usbDeviceContexts.values()) {
            if (other != context && other.advertisedHapticsPcm) {
                return false;
            }
        }
        if (!DualSenseHaptics.isAvailable(activityContext)) {
            return false;
        }
        context.advertisedHapticsPcm = true;
        return true;
    }

    /**
     * The controller that advertised LI_CCAP_HAPTICS_PCM left: close the actuator track now (its
     * USB audio output is gone, and a track whose preferred device vanished falls back to the
     * default route, i.e. the phone speaker) and allow a re-plugged DualSense to claim and open
     * the coils again.
     */
    private void releaseWaveformHaptics(GenericControllerContext context) {
        if (!context.advertisedHapticsPcm) {
            return;
        }
        context.advertisedHapticsPcm = false;
        context.speakerOwner = 0;
        synchronized (waveformHapticsLock) {
            if (waveformHaptics != null) {
                waveformHaptics.close();
                waveformHaptics = null;
            }
            waveformHapticsTried = false;
            waveformHapticsEpoch++;
        }
    }

    // Rumble on the voice coils (Rumble feel = Haptic, after DELOS-STREAM/DELOS-android@7367a765 and
    // @44b98b30): ordinary rumble for the claimed wired DualSense is synthesized into the same
    // 4-channel output as the native haptics. Guarded by waveformHapticsLock.
    // The context whose rumble is on the voice coils now (its motors were stopped), or null
    private InputDeviceContext voiceCoilOwner;
    // Native haptic PCM (0x5601) arrived: it owns the voice coils for the rest of the stream
    private boolean nativeHapticsReceived;

    /**
     * Whether a DualSense arrival plays rumble on the voice coils: Rumble feel is Haptic, exactly
     * one DualSense is on USB with its 4-channel audio, and no other context claimed them (the
     * first DualSense to arrive, as for the native haptics). The others keep motor rumble.
     */
    private boolean claimVoiceCoilRumble(InputDeviceContext context) {
        boolean claim = voiceCoilRumbleEnabled &&
                DualSenseHaptics.isDualSense(context.vendorId, context.productId);
        if (claim) {
            for (InputDeviceContext other : inputDeviceContextSnapshot) {
                if (other != context && other.voiceCoilRumble) {
                    claim = false;
                    break;
                }
            }
        }
        if (claim) {
            claim = DualSenseHaptics.isAvailable(activityContext);
        }
        context.voiceCoilRumble = claim;
        if (!claim) {
            synchronized (waveformHapticsLock) {
                if (voiceCoilOwner == context) {
                    stopVoiceCoilRumble(true);
                }
            }
        }
        return claim;
    }

    /**
     * The voice-coil rumble controller left: stop the synthesis and close the output (its USB
     * audio device is gone), so a re-plugged DualSense claims and opens it again.
     */
    private void releaseVoiceCoilRumble(InputDeviceContext context) {
        if (!context.voiceCoilRumble) {
            return;
        }
        context.voiceCoilRumble = false;
        synchronized (waveformHapticsLock) {
            if (voiceCoilOwner == context) {
                voiceCoilOwner = null;
            }
            if (waveformHaptics != null) {
                waveformHaptics.close();
                waveformHaptics = null;
            }
            waveformHapticsTried = false;
            waveformHapticsEpoch++;
        }
    }

    /**
     * Plays the context's (shaped, intensity-scaled) motor values on the voice coils. False when
     * the motors must play them instead: native haptics took over, the output isn't open (yet;
     * the first nonzero rumble starts opening it), or it failed.
     */
    private boolean rumbleOnVoiceCoils(InputDeviceContext context, short lowFreqMotor, short highFreqMotor) {
        synchronized (waveformHapticsLock) {
            if (stopped || nativeHapticsReceived || !context.voiceCoilRumble) {
                return false;
            }
            if (voiceCoilOwner != null && voiceCoilOwner != context) {
                // One pad owns the voice coils
                return false;
            }
            if (waveformHaptics == null) {
                if (!waveformHapticsTried && (lowFreqMotor != 0 || highFreqMotor != 0)) {
                    openWaveformHaptics(context.controllerNumber);
                }
                voiceCoilOwner = null;
                return false;
            }
            if (voiceCoilOwner == null) {
                // Taking over: motors still running would otherwise keep going
                voiceCoilOwner = context;
                stopMotors(context);
                LimeLog.info("DualSense rumble on the voice coils for controller " + context.controllerNumber);
            }
            if (!waveformHaptics.setRumble(lowFreqMotor, highFreqMotor)) {
                // Output closed (rerouted or failed): back to the motors for good
                waveformHaptics = null;
                voiceCoilOwner = null;
                return false;
            }
            return true;
        }
    }

    /**
     * Stops and flushes synthesized rumble. With {@code replayOnMotors}, the owner's current
     * rumble continues on its motors. Call with waveformHapticsLock held.
     */
    private void stopVoiceCoilRumble(boolean replayOnMotors) {
        InputDeviceContext owner = voiceCoilOwner;
        if (owner == null) {
            return;
        }
        voiceCoilOwner = null;
        if (waveformHaptics != null) {
            waveformHaptics.stopRumble();
        }
        LimeLog.info("DualSense rumble back on the motors for controller " + owner.controllerNumber);
        if (replayOnMotors && (owner.lowFreqMotor != 0 || owner.highFreqMotor != 0)) {
            owner.lastSentRumbleState = -1;
            rumbleMotors(owner);
        }
    }

    private void stopMotors(InputDeviceContext context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context.vibratorManager != null) {
            context.vibratorManager.cancel();
        }
        else if (context.vibrator != null) {
            context.vibrator.cancel();
        }
        // Motors are off now; switching back must send the values again
        context.lastSentRumbleState = 0;
    }

    /**
     * Speaker audio rides on the endpoint the haptics claim found: for a context that just
     * claimed it and reports as LI_CTYPE_PS, returns a fresh nonzero speaker owner for its
     * arrival (LI_CCAP_PS_SPEAKER_PCM; that bit means something else for other types). 0
     * otherwise. Call after {@link #claimWaveformHaptics}.
     */
    private long claimSpeakerPcm(GenericControllerContext context, byte type) {
        long owner = 0;
        if (context.advertisedHapticsPcm && type == MoonBridge.LI_CTYPE_PS) {
            owner = nextSpeakerOwner.incrementAndGet();
        }
        context.speakerOwner = owner;
        return owner;
    }

    /** Sends the arrival, with the speaker owner binding when the speaker is claimed. */
    private void sendArrival(GenericControllerContext context, byte type, int supportedButtonFlags,
                             short capabilities) {
        long speakerOwner = claimSpeakerPcm(context, type);
        // The model (high nibble) reaches only hosts that advertise it; moonlight-common-c sends
        // everyone else the plain family.
        byte arrivalType = ControllerModel.pack(type,
                MoonBridge.guessControllerModel(context.vendorId, context.productId));
        LimeLog.info("Controller " + context.controllerNumber + " arrival: type " + type +
                " model " + ControllerModel.modelOf(arrivalType));
        if (speakerOwner != 0) {
            conn.sendControllerSpeakerArrivalEvent((byte)context.controllerNumber, getActiveControllerMask(),
                    arrivalType, supportedButtonFlags, (short)(capabilities | MoonBridge.LI_CCAP_PS_SPEAKER_PCM),
                    speakerOwner);
        }
        else {
            conn.sendControllerArrivalEvent((byte)context.controllerNumber, getActiveControllerMask(),
                    arrivalType, supportedButtonFlags, capabilities);
        }
    }

    /**
     * Opens the 4-channel output off the control receive thread (AudioManager lookup and
     * AudioTrack start can take a while) and publishes it under the lock, unless the stream
     * stopped or the claiming controller left meanwhile. Call with waveformHapticsLock held.
     */
    private void openWaveformHaptics(short controllerNumber) {
        waveformHapticsTried = true;
        final int epoch = waveformHapticsEpoch;
        backgroundThreadHandler.post(() -> {
            DualSenseHaptics output = DualSenseHaptics.open(activityContext);
            LimeLog.info("DualSense haptics/speaker output for controller " + controllerNumber + ": " +
                    (output != null ? "open" : "unavailable, rumble only"));
            if (output == null) {
                return;
            }
            synchronized (waveformHapticsLock) {
                if (stopped || epoch != waveformHapticsEpoch || waveformHaptics != null) {
                    output.close();
                    return;
                }
                waveformHaptics = output;
                // Rumble that started while the output was opening moves to the voice coils now
                // rather than at the host's next rumble change
                for (InputDeviceContext context : inputDeviceContextSnapshot) {
                    if (context.voiceCoilRumble && (context.lowFreqMotor != 0 || context.highFreqMotor != 0)) {
                        rumbleOnVoiceCoils(context, context.lowFreqMotor, context.highFreqMotor);
                    }
                }
            }
        });
    }

    private boolean takesWaveformHaptics(short controllerNumber) {
        for (InputDeviceContext context : inputDeviceContextSnapshot) {
            if (context.advertisedHapticsPcm && context.assignedControllerNumber &&
                    context.controllerNumber == controllerNumber) {
                return true;
            }
        }
        for (UsbDeviceContext context : usbDeviceContexts.values()) {
            if (context.advertisedHapticsPcm && context.assignedControllerNumber &&
                    context.controllerNumber == controllerNumber) {
                return true;
            }
        }
        return false;
    }

    /**
     * Controller haptic PCM from the host (0x5601) for the wired DualSense that advertised
     * LI_CCAP_HAPTICS_PCM. Runs on the control receive thread; every write is non-blocking.
     */
    public void handleControllerHaptics(short controllerNumber, byte[] pcm, int frames) {
        if (stopped || !waveformHapticsEnabled || !takesWaveformHaptics(controllerNumber)) {
            return;
        }
        synchronized (waveformHapticsLock) {
            if (stopped) {
                return;
            }
            if (!nativeHapticsReceived && !DualSenseHaptics.isSilent(pcm, frames)) {
                // Native waveforms own the voice coils for the rest of the stream: synthesized
                // rumble stops at once and rumble goes back to the motors
                nativeHapticsReceived = true;
                stopVoiceCoilRumble(true);
            }
            if (waveformHaptics == null) {
                // Idle silence doesn't open the endpoint; PCM is dropped until it is open
                if (!waveformHapticsTried && !DualSenseHaptics.isSilent(pcm, frames)) {
                    openWaveformHaptics(controllerNumber);
                }
                return;
            }
            if (!waveformHaptics.play(pcm, frames)) {
                waveformHaptics = null;
            }
        }
    }

    private boolean takesSpeakerPcm(short controllerNumber, long owner) {
        for (InputDeviceContext context : inputDeviceContextSnapshot) {
            if (context.advertisedHapticsPcm && context.assignedControllerNumber &&
                    context.controllerNumber == controllerNumber && context.speakerOwner == owner) {
                return true;
            }
        }
        for (UsbDeviceContext context : usbDeviceContexts.values()) {
            if (context.advertisedHapticsPcm && context.assignedControllerNumber &&
                    context.controllerNumber == controllerNumber && context.speakerOwner == owner) {
                return true;
            }
        }
        return false;
    }

    /**
     * Controller speaker PCM from the host (0x5602) for the wired DualSense arrival that
     * advertised LI_CCAP_PS_SPEAKER_PCM with {@code owner}; PCM for another owner (an earlier
     * arrival or session) is dropped. Plays on channels 1-2 of the same 4-channel output as the
     * haptics. Runs on the control receive thread; never blocks on audio.
     */
    public void handleControllerSpeakerPcm(short controllerNumber, long owner, int generation, int sequence,
                                           long samplePosition, int flags, byte[] pcm, int frames) {
        if (stopped || !waveformHapticsEnabled || owner == 0 || !takesSpeakerPcm(controllerNumber, owner)) {
            return;
        }
        synchronized (waveformHapticsLock) {
            if (stopped) {
                return;
            }
            if (waveformHaptics == null) {
                // Idle silence doesn't open the endpoint; PCM is dropped until it is open
                if (!waveformHapticsTried && !DualSenseHaptics.isSilent(pcm, frames)) {
                    openWaveformHaptics(controllerNumber);
                }
                return;
            }
            if (!waveformHaptics.playSpeaker(owner, generation, sequence, samplePosition, flags, pcm, frames)) {
                waveformHaptics = null;
            }
        }
    }

    /**
     * A Steam Controller (2026) settings write from the host, for the driver-fed controller that
     * advertised LI_CCAP_STEAM_SETTINGS. The in-app Bluetooth driver applies it to the real unit.
     */
    public void handleSteamSettings(short controllerNumber, byte command, byte[] triples) {
        if (stopped || triples == null) {
            return;
        }
        for (UsbDeviceContext deviceContext : usbDeviceContexts.values()) {
            if (deviceContext.assignedControllerNumber && deviceContext.controllerNumber == controllerNumber) {
                deviceContext.device.steamSettings(command, triples);
            }
        }
    }

    private SensorEventListener createSensorListener(final short controllerNumber, final byte motionType, final boolean needsDeviceOrientationCorrection) {
        return new SensorEventListener() {
            private float[] lastValues = new float[3];

            @Override
            public void onSensorChanged(SensorEvent sensorEvent) {
                // Android will invoke our callback any time we get a new reading,
                // even if the values are the same as last time. Don't report a
                // duplicate set of values to save bandwidth.
                if (sensorEvent.values[0] == lastValues[0] &&
                        sensorEvent.values[1] == lastValues[1] &&
                        sensorEvent.values[2] == lastValues[2]) {
                    return;
                }
                else {
                    lastValues[0] = sensorEvent.values[0];
                    lastValues[1] = sensorEvent.values[1];
                    lastValues[2] = sensorEvent.values[2];
                }

                int x = 0;
                int y = 1;
                int z = 2;
                int xFactor = 1;
                int yFactor = 1;
                int zFactor = 1;

                if (needsDeviceOrientationCorrection) {
                    int deviceRotation = UiHelper.getDisplay(activityContext).getRotation();
                    switch (deviceRotation) {
                        case Surface.ROTATION_0:
                        case Surface.ROTATION_180:
                            x = 0;
                            y = 2;
                            z = 1;
                            break;

                        case Surface.ROTATION_90:
                        case Surface.ROTATION_270:
                            x = 1;
                            y = 2;
                            z = 0;
                            break;
                    }

                    switch (deviceRotation) {
                        case Surface.ROTATION_0:
                            zFactor = -1;
                            break;
                        case Surface.ROTATION_90:
                            xFactor = -1;
                            zFactor = -1;
                            break;
                        case Surface.ROTATION_180:
                            xFactor = -1;
                            break;
                        case Surface.ROTATION_270:
                            break;
                    }
                }

                if (motionType == MoonBridge.LI_MOTION_TYPE_GYRO) {
                    // Convert from rad/s to deg/s
                    conn.sendControllerMotionEvent((byte) controllerNumber,
                            motionType,
                            sensorEvent.values[x] * xFactor * 57.2957795f,
                            sensorEvent.values[y] * yFactor * 57.2957795f,
                            sensorEvent.values[z] * zFactor * 57.2957795f);
                }
                else {
                    // Pass m/s^2 directly without conversion
                    conn.sendControllerMotionEvent((byte) controllerNumber,
                            motionType,
                            sensorEvent.values[x] * xFactor,
                            sensorEvent.values[y] * yFactor,
                            sensorEvent.values[z] * zFactor);
                }
            }

            @Override
            public void onAccuracyChanged(Sensor sensor, int accuracy) {}
        };
    }

    public void handleSetMotionEventState(final short controllerNumber, final byte motionType, short reportRateHz) {
        if (stopped) {
            return;
        }

        // Driver-fed controllers (USB/BLE drivers) bring their own IMU; just remember what the
        // host enabled so reportControllerMotion() only forwards requested sensors.
        // The Steam Controller's IMU reports at 250 Hz and the host asks for that rate.
        // The wire rate is uint16_t, even though JNI represents it as a Java short.
        short driverRateHz = (short) Math.min(250, reportRateHz & 0xFFFF);
        for (UsbDeviceContext deviceContext : usbDeviceContexts.values()) {
            if (deviceContext.controllerNumber == controllerNumber) {
                synchronized (deviceContext) {
                    // Publish the rate and deadline together to the driver's binder thread.
                    switch (motionType) {
                        case MoonBridge.LI_MOTION_TYPE_ACCEL:
                            deviceContext.accelReportRateHz = driverRateHz;
                            deviceContext.nextAccelReportNs = 0;
                            break;
                        case MoonBridge.LI_MOTION_TYPE_GYRO:
                            deviceContext.gyroReportRateHz = driverRateHz;
                            deviceContext.nextGyroReportNs = 0;
                            break;
                    }
                }
            }
        }

        // Report rate is restricted to <= 200 Hz without the HIGH_SAMPLING_RATE_SENSORS permission
        reportRateHz = (short) Math.min(200, reportRateHz & 0xFFFF);

        // Control-stream callback thread: use the snapshot (see inputDeviceContextSnapshot).
        for (InputDeviceContext deviceContext : inputDeviceContextSnapshot) {

            if (deviceContext.controllerNumber == controllerNumber) {
                // Store the desired report rate even if we don't have sensors. In some cases,
                // input devices can be reconfigured at runtime which results in a change where
                // sensors disappear and reappear. By storing the desired report rate, we can
                // reapply the desired motion sensor configuration after they reappear.
                switch (motionType) {
                    case MoonBridge.LI_MOTION_TYPE_ACCEL:
                        deviceContext.accelReportRateHz = reportRateHz;
                        break;
                    case MoonBridge.LI_MOTION_TYPE_GYRO:
                        deviceContext.gyroReportRateHz = reportRateHz;
                        break;
                }

                backgroundThreadHandler.removeCallbacks(deviceContext.enableSensorRunnable);

                SensorManager sm = deviceContext.sensorManager;
                if (sm == null) {
                    continue;
                }

                switch (motionType) {
                    case MoonBridge.LI_MOTION_TYPE_ACCEL:
                        if (deviceContext.accelListener != null) {
                            sm.unregisterListener(deviceContext.accelListener);
                            deviceContext.accelListener = null;
                        }

                        // Enable the accelerometer if requested
                        Sensor accelSensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                        if (reportRateHz != 0 && accelSensor != null) {
                            deviceContext.accelListener = createSensorListener(controllerNumber, motionType, sm == deviceSensorManager);
                            sm.registerListener(deviceContext.accelListener, accelSensor, 1000000 / reportRateHz);
                        }
                        break;
                    case MoonBridge.LI_MOTION_TYPE_GYRO:
                        if (deviceContext.gyroListener != null) {
                            sm.unregisterListener(deviceContext.gyroListener);
                            deviceContext.gyroListener = null;
                        }

                        // Enable the gyroscope if requested
                        Sensor gyroSensor = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
                        if (reportRateHz != 0 && gyroSensor != null) {
                            deviceContext.gyroListener = createSensorListener(controllerNumber, motionType, sm == deviceSensorManager);
                            sm.registerListener(deviceContext.gyroListener, gyroSensor, 1000000 / reportRateHz);
                        }
                        break;
                }
                break;
            }
        }
    }

    public void handleSetControllerLED(short controllerNumber, byte r, byte g, byte b) {
        if (stopped) {
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            for (InputDeviceContext deviceContext : inputDeviceContextSnapshot) {
                // Ignore input devices without an RGB LED
                if (deviceContext.controllerNumber == controllerNumber && deviceContext.hasRgbLed) {
                    // Convert the RGB components into the integer value that LightState uses
                    deviceContext.ledArgbValue = 0xFF000000 | ((r << 16) & 0xFF0000) | ((g << 8) & 0xFF00) | (b & 0xFF);

                    backgroundThreadHandler.removeCallbacks(deviceContext.setLedStateRunnable);
                    backgroundThreadHandler.post(deviceContext.setLedStateRunnable);
                }
            }
        }
    }

    public boolean handleButtonUp(KeyEvent event) {
        InputDeviceContext context = getContextForEvent(event);
        if (context == null) {
            return true;
        }

        int keyCode = handleRemapping(context, event);
        if (keyCode < 0) {
            return (keyCode == REMAP_CONSUME);
        }

        if (prefConfig.flipFaceButtons) {
            keyCode = handleFlipFaceButtons(keyCode);
        }

        // If the button hasn't been down long enough, sleep for a bit before sending the up event
        // This allows "instant" button presses (like OUYA's virtual menu button) to work. This
        // path should not be triggered during normal usage.
        int buttonDownTime = (int)(event.getEventTime() - event.getDownTime());
        if (buttonDownTime < ControllerHandler.MINIMUM_BUTTON_DOWN_TIME_MS)
        {
            // Since our sleep time is so short (<= 25 ms), it shouldn't cause a problem doing this
            // in the UI thread.
            try {
                Thread.sleep(ControllerHandler.MINIMUM_BUTTON_DOWN_TIME_MS - buttonDownTime);
            } catch (InterruptedException e) {
                e.printStackTrace();

                // InterruptedException clears the thread's interrupt status. Since we can't
                // handle that here, we will re-interrupt the thread to set the interrupt
                // status back to true.
                Thread.currentThread().interrupt();
            }
        }

        switch (keyCode) {
        case KeyEvent.KEYCODE_BUTTON_MODE:
            context.inputMap &= ~ControllerPacket.SPECIAL_BUTTON_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_START:
        case KeyEvent.KEYCODE_MENU:
            // Sometimes we'll get a spurious key up event on controller disconnect.
            // Make sure it's real by checking that the key is actually down before taking
            // any action.
            if ((context.inputMap & ControllerPacket.PLAY_FLAG) != 0 &&
                    event.getEventTime() - context.startDownTime > ControllerHandler.START_DOWN_TIME_MOUSE_MODE_MS &&
                    prefConfig.mouseEmulation) {
                context.toggleMouseEmulation();
            }
            context.inputMap &= ~ControllerPacket.PLAY_FLAG;
            break;
        case KeyEvent.KEYCODE_BACK:
        case KeyEvent.KEYCODE_BUTTON_SELECT:
            context.inputMap &= ~ControllerPacket.BACK_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_LEFT:
            if (context.hatXAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap &= ~ControllerPacket.LEFT_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_RIGHT:
            if (context.hatXAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap &= ~ControllerPacket.RIGHT_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_UP:
            if (context.hatYAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap &= ~ControllerPacket.UP_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_DOWN:
            if (context.hatYAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap &= ~ControllerPacket.DOWN_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_UP_LEFT:
            if (context.hatXAxisUsed && context.hatYAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap &= ~(ControllerPacket.UP_FLAG | ControllerPacket.LEFT_FLAG);
            break;
        case KeyEvent.KEYCODE_DPAD_UP_RIGHT:
            if (context.hatXAxisUsed && context.hatYAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap &= ~(ControllerPacket.UP_FLAG | ControllerPacket.RIGHT_FLAG);
            break;
        case KeyEvent.KEYCODE_DPAD_DOWN_LEFT:
            if (context.hatXAxisUsed && context.hatYAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap &= ~(ControllerPacket.DOWN_FLAG | ControllerPacket.LEFT_FLAG);
            break;
        case KeyEvent.KEYCODE_DPAD_DOWN_RIGHT:
            if (context.hatXAxisUsed && context.hatYAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap &= ~(ControllerPacket.DOWN_FLAG | ControllerPacket.RIGHT_FLAG);
            break;
        case KeyEvent.KEYCODE_BUTTON_B:
            context.inputMap &= ~ControllerPacket.B_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_CENTER:
        case KeyEvent.KEYCODE_BUTTON_A:
            context.inputMap &= ~ControllerPacket.A_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_X:
            context.inputMap &= ~ControllerPacket.X_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_Y:
            context.inputMap &= ~ControllerPacket.Y_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_L1:
            context.inputMap &= ~ControllerPacket.LB_FLAG;
            context.lastLbUpTime = event.getEventTime();
            break;
        case KeyEvent.KEYCODE_BUTTON_R1:
            context.inputMap &= ~ControllerPacket.RB_FLAG;
            context.lastRbUpTime = event.getEventTime();
            break;
        case KeyEvent.KEYCODE_BUTTON_THUMBL:
            context.inputMap &= ~ControllerPacket.LS_CLK_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_THUMBR:
            context.inputMap &= ~ControllerPacket.RS_CLK_FLAG;
            break;
        case KeyEvent.KEYCODE_MEDIA_RECORD: // Xbox Series X Share button
            context.inputMap &= ~ControllerPacket.MISC_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_1: // PS4/PS5 touchpad button (prior to 4.10)
            context.inputMap &= ~ControllerPacket.TOUCHPAD_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_L2:
            if (context.leftTriggerAxisUsed) {
                // Suppress this digital event if an analog trigger is active
                return true;
            }
            context.leftTrigger = 0;
            break;
        case KeyEvent.KEYCODE_BUTTON_R2:
            if (context.rightTriggerAxisUsed) {
                // Suppress this digital event if an analog trigger is active
                return true;
            }
            context.rightTrigger = 0;
            break;
        case KeyEvent.KEYCODE_UNKNOWN:
            // Paddles aren't mapped in any of the Android key layout files,
            // so we need to handle the evdev key codes directly.
            if (context.hasPaddles) {
                switch (event.getScanCode()) {
                    case 0x2c4: // BTN_TRIGGER_HAPPY5
                        context.inputMap &= ~ControllerPacket.PADDLE1_FLAG;
                        break;
                    case 0x2c5: // BTN_TRIGGER_HAPPY6
                        context.inputMap &= ~ControllerPacket.PADDLE2_FLAG;
                        break;
                    case 0x2c6: // BTN_TRIGGER_HAPPY7
                        context.inputMap &= ~ControllerPacket.PADDLE3_FLAG;
                        break;
                    case 0x2c7: // BTN_TRIGGER_HAPPY8
                        context.inputMap &= ~ControllerPacket.PADDLE4_FLAG;
                        break;
                    default:
                        return false;
                }
            }
            else {
                return false;
            }
            break;
        default:
            return false;
        }

        // Check if we're emulating the select button
        if ((context.emulatingButtonFlags & ControllerHandler.EMULATING_SELECT) != 0)
        {
            // If either start or LB is up, select comes up too
            if ((context.inputMap & ControllerPacket.PLAY_FLAG) == 0 ||
                (context.inputMap & ControllerPacket.LB_FLAG) == 0)
            {
                context.inputMap &= ~ControllerPacket.BACK_FLAG;

                context.emulatingButtonFlags &= ~ControllerHandler.EMULATING_SELECT;
            }
        }

        // Check if we're emulating the special button
        if ((context.emulatingButtonFlags & ControllerHandler.EMULATING_SPECIAL) != 0)
        {
            // If either start or select and RB is up, the special button comes up too
            if ((context.inputMap & ControllerPacket.PLAY_FLAG) == 0 ||
                ((context.inputMap & ControllerPacket.BACK_FLAG) == 0 &&
                 (context.inputMap & ControllerPacket.RB_FLAG) == 0))
            {
                context.inputMap &= ~ControllerPacket.SPECIAL_BUTTON_FLAG;

                context.emulatingButtonFlags &= ~ControllerHandler.EMULATING_SPECIAL;
            }
        }

        // Check if we're emulating the touchpad button
        if ((context.emulatingButtonFlags & ControllerHandler.EMULATING_TOUCHPAD) != 0)
        {
            // If either select or LB is up, touchpad comes up too
            if ((context.inputMap & ControllerPacket.BACK_FLAG) == 0 ||
                    (context.inputMap & ControllerPacket.LB_FLAG) == 0)
            {
                context.inputMap &= ~ControllerPacket.TOUCHPAD_FLAG;

                context.emulatingButtonFlags &= ~ControllerHandler.EMULATING_TOUCHPAD;
            }
        }

        sendControllerInputPacket(context);

        if (context.pendingExit && context.inputMap == 0) {
            // All buttons from the quit combo are lifted. Finish the activity now.
            activityContext.finish();
        }

        return true;
    }

    public boolean handleButtonDown(KeyEvent event) {
        InputDeviceContext context = getContextForEvent(event);
        if (context == null) {
            return true;
        }

        int keyCode = handleRemapping(context, event);
        if (keyCode < 0) {
            return (keyCode == REMAP_CONSUME);
        }

        if (prefConfig.flipFaceButtons) {
            keyCode = handleFlipFaceButtons(keyCode);
        }

        switch (keyCode) {
        case KeyEvent.KEYCODE_BUTTON_MODE:
            context.hasMode = true;
            context.inputMap |= ControllerPacket.SPECIAL_BUTTON_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_START:
        case KeyEvent.KEYCODE_MENU:
            if (event.getRepeatCount() == 0) {
                context.startDownTime = event.getEventTime();
            }
            context.inputMap |= ControllerPacket.PLAY_FLAG;
            break;
        case KeyEvent.KEYCODE_BACK:
        case KeyEvent.KEYCODE_BUTTON_SELECT:
            context.hasSelect = true;
            context.inputMap |= ControllerPacket.BACK_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_LEFT:
            if (context.hatXAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap |= ControllerPacket.LEFT_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_RIGHT:
            if (context.hatXAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap |= ControllerPacket.RIGHT_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_UP:
            if (context.hatYAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap |= ControllerPacket.UP_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_DOWN:
            if (context.hatYAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap |= ControllerPacket.DOWN_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_UP_LEFT:
            if (context.hatXAxisUsed && context.hatYAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap |= ControllerPacket.UP_FLAG | ControllerPacket.LEFT_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_UP_RIGHT:
            if (context.hatXAxisUsed && context.hatYAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap |= ControllerPacket.UP_FLAG | ControllerPacket.RIGHT_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_DOWN_LEFT:
            if (context.hatXAxisUsed && context.hatYAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap |= ControllerPacket.DOWN_FLAG | ControllerPacket.LEFT_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_DOWN_RIGHT:
            if (context.hatXAxisUsed && context.hatYAxisUsed) {
                // Suppress this duplicate event if we have a hat
                return true;
            }
            context.inputMap |= ControllerPacket.DOWN_FLAG | ControllerPacket.RIGHT_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_B:
            context.inputMap |= ControllerPacket.B_FLAG;
            break;
        case KeyEvent.KEYCODE_DPAD_CENTER:
        case KeyEvent.KEYCODE_BUTTON_A:
            context.inputMap |= ControllerPacket.A_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_X:
            context.inputMap |= ControllerPacket.X_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_Y:
            context.inputMap |= ControllerPacket.Y_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_L1:
            context.inputMap |= ControllerPacket.LB_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_R1:
            context.inputMap |= ControllerPacket.RB_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_THUMBL:
            context.inputMap |= ControllerPacket.LS_CLK_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_THUMBR:
            context.inputMap |= ControllerPacket.RS_CLK_FLAG;
            break;
        case KeyEvent.KEYCODE_MEDIA_RECORD: // Xbox Series X Share button
            context.inputMap |= ControllerPacket.MISC_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_1: // PS4/PS5 touchpad button (prior to 4.10)
            context.inputMap |= ControllerPacket.TOUCHPAD_FLAG;
            break;
        case KeyEvent.KEYCODE_BUTTON_L2:
            if (context.leftTriggerAxisUsed) {
                // Suppress this digital event if an analog trigger is active
                return true;
            }
            context.leftTrigger = (byte)0xFF;
            break;
        case KeyEvent.KEYCODE_BUTTON_R2:
            if (context.rightTriggerAxisUsed) {
                // Suppress this digital event if an analog trigger is active
                return true;
            }
            context.rightTrigger = (byte)0xFF;
            break;
        case KeyEvent.KEYCODE_UNKNOWN:
            // Paddles aren't mapped in any of the Android key layout files,
            // so we need to handle the evdev key codes directly.
            if (context.hasPaddles) {
                switch (event.getScanCode()) {
                    case 0x2c4: // BTN_TRIGGER_HAPPY5
                        context.inputMap |= ControllerPacket.PADDLE1_FLAG;
                        break;
                    case 0x2c5: // BTN_TRIGGER_HAPPY6
                        context.inputMap |= ControllerPacket.PADDLE2_FLAG;
                        break;
                    case 0x2c6: // BTN_TRIGGER_HAPPY7
                        context.inputMap |= ControllerPacket.PADDLE3_FLAG;
                        break;
                    case 0x2c7: // BTN_TRIGGER_HAPPY8
                        context.inputMap |= ControllerPacket.PADDLE4_FLAG;
                        break;
                    default:
                        return false;
                }
            }
            else {
                return false;
            }
            break;
        default:
            return false;
        }

        // Start+Back+LB+RB is the quit combo
        if (context.inputMap == (ControllerPacket.BACK_FLAG | ControllerPacket.PLAY_FLAG |
                                 ControllerPacket.LB_FLAG | ControllerPacket.RB_FLAG)) {
            // Wait for the combo to lift and then finish the activity
            context.pendingExit = true;
        }

        // Start+LB acts like select for controllers with one button
        if (!context.hasSelect) {
            if (context.inputMap == (ControllerPacket.PLAY_FLAG | ControllerPacket.LB_FLAG) ||
                    (context.inputMap == ControllerPacket.PLAY_FLAG &&
                            event.getEventTime() - context.lastLbUpTime <= MAXIMUM_BUMPER_UP_DELAY_MS))
            {
                context.inputMap &= ~(ControllerPacket.PLAY_FLAG | ControllerPacket.LB_FLAG);
                context.inputMap |= ControllerPacket.BACK_FLAG;

                context.emulatingButtonFlags |= ControllerHandler.EMULATING_SELECT;
            }
        }
        else if (context.needsClickpadEmulation) {
            // Select+LB acts like the clickpad when we're faking a PS4 controller for motion support
            if (context.inputMap == (ControllerPacket.BACK_FLAG | ControllerPacket.LB_FLAG) ||
                    (context.inputMap == ControllerPacket.BACK_FLAG &&
                            event.getEventTime() - context.lastLbUpTime <= MAXIMUM_BUMPER_UP_DELAY_MS))
            {
                context.inputMap &= ~(ControllerPacket.BACK_FLAG | ControllerPacket.LB_FLAG);
                context.inputMap |= ControllerPacket.TOUCHPAD_FLAG;

                context.emulatingButtonFlags |= ControllerHandler.EMULATING_TOUCHPAD;
            }
        }

        // If there is a physical select button, we'll use Start+Select as the special button combo
        // otherwise we'll use Start+RB.
        if (!context.hasMode) {
            if (context.hasSelect) {
                if (context.inputMap == (ControllerPacket.PLAY_FLAG | ControllerPacket.BACK_FLAG)) {
                    context.inputMap &= ~(ControllerPacket.PLAY_FLAG | ControllerPacket.BACK_FLAG);
                    context.inputMap |= ControllerPacket.SPECIAL_BUTTON_FLAG;

                    context.emulatingButtonFlags |= ControllerHandler.EMULATING_SPECIAL;
                }
            }
            else {
                if (context.inputMap == (ControllerPacket.PLAY_FLAG | ControllerPacket.RB_FLAG) ||
                        (context.inputMap == ControllerPacket.PLAY_FLAG &&
                                event.getEventTime() - context.lastRbUpTime <= MAXIMUM_BUMPER_UP_DELAY_MS))
                {
                    context.inputMap &= ~(ControllerPacket.PLAY_FLAG | ControllerPacket.RB_FLAG);
                    context.inputMap |= ControllerPacket.SPECIAL_BUTTON_FLAG;

                    context.emulatingButtonFlags |= ControllerHandler.EMULATING_SPECIAL;
                }
            }
        }

        // We don't need to send repeat key down events, but the platform
        // sends us events that claim to be repeats but they're from different
        // devices, so we just send them all and deal with some duplicates.
        sendControllerInputPacket(context);
        return true;
    }

    public void reportOscState(int buttonFlags,
                               short leftStickX, short leftStickY,
                               short rightStickX, short rightStickY,
                               byte leftTrigger, byte rightTrigger) {
        defaultContext.leftStickX = leftStickX;
        defaultContext.leftStickY = leftStickY;

        defaultContext.rightStickX = rightStickX;
        defaultContext.rightStickY = rightStickY;

        defaultContext.leftTrigger = leftTrigger;
        defaultContext.rightTrigger = rightTrigger;

        defaultContext.inputMap = buttonFlags;

        sendControllerInputPacket(defaultContext);
    }

    // A driver-fed stick axis over the full signed range. Scaling by 0x7FFE left a
    // fully pushed stick one count short of 32767, and Steam's controller test
    // waits for the Steam Controller's left stick to sit at exact full scale while
    // it circles (the host probe passes the step at 32767 and stalls at 32766), so
    // a streamed Steam Controller could never finish it. Rounded, not truncated, so
    // the controller's own values survive the float round trip.
    private static short driverStickAxis(float value) {
        return (short) Math.max(-0x7FFF, Math.min(0x7FFF, Math.round(value * 0x7FFF)));
    }

    @Override
    public void reportControllerState(int controllerId, int buttonFlags,
                                      float leftStickX, float leftStickY,
                                      float rightStickX, float rightStickY,
                                      float leftTrigger, float rightTrigger) {
        // Keep driver callbacks inside the same lifecycle gate as removal and stop.
        // Native input is process-wide; an admitted send must finish before retirement.
        synchronized (controllerMaskLock) {
            if (stopped) {
                return;
            }
            GenericControllerContext context = usbDeviceContexts.get(controllerId);
            if (context == null || suppressedForFocus(context)) {
                return;
            }

            // Per-device scratch vectors: this runs on the driver's binder thread (one per
            // device) while handleMotionEvent uses the handler's cached one on the main thread.
            // A Steam Controller reports at 250 Hz; allocating two per report is needless churn.
            Vector2d leftStickVector = context.driverLeftStick;
            leftStickVector.initialize(leftStickX, leftStickY);

            handleDeadZone(leftStickVector, context.leftStickDeadzoneRadius);

            context.leftStickX = driverStickAxis(leftStickVector.getX());
            context.leftStickY = driverStickAxis(-leftStickVector.getY());

            Vector2d rightStickVector = context.driverRightStick;
            rightStickVector.initialize(rightStickX, rightStickY);

            handleDeadZone(rightStickVector, context.rightStickDeadzoneRadius);

            context.rightStickX = driverStickAxis(rightStickVector.getX());
            context.rightStickY = driverStickAxis(-rightStickVector.getY());

            leftTrigger = applyTriggerDeadzone(leftTrigger, context.triggerDeadzone, context.triggerDeadzoneRescale);
            rightTrigger = applyTriggerDeadzone(rightTrigger, context.triggerDeadzone, context.triggerDeadzoneRescale);

            context.leftTrigger = (byte)(leftTrigger * 0xFF);
            context.rightTrigger = (byte)(rightTrigger * 0xFF);

            context.inputMap = buttonFlags;

            sendControllerInputPacket(context);
        }
    }

    @Override
    public void reportControllerMotion(int controllerId, byte motionType, float motionX, float motionY, float motionZ) {
        synchronized (controllerMaskLock) {
            if (stopped) {
                return;
            }
            UsbDeviceContext context = usbDeviceContexts.get(controllerId);
            if (context == null || suppressedForFocus(context)) {
                return;
            }
            synchronized (context) {
                // Driver-fed controllers sample at their native rate (the Steam Controller's IMU
                // at 250 Hz). Only forward what the host enabled; rate 0 means it never asked.
                short reportRateHz = motionType == MoonBridge.LI_MOTION_TYPE_GYRO
                        ? context.gyroReportRateHz : context.accelReportRateHz;
                if (reportRateHz == 0) {
                    return;
                }
                // The host asks for what its virtual pad consumes (the Steam profile asks for the
                // native rate, which passes everything through). Lower rates are decimated with a
                // credit scheme: BLE delivers notifications in bursts once per connection
                // interval, so a per-sample deadline admitted one sample per burst and starved
                // the stream. Credits accrue over a burst window and a burst may spend them; the
                // long-run average still converges to the requested rate.
                if (reportRateHz < NATIVE_MOTION_RATE_HZ) {
                    long now = System.nanoTime();
                    boolean gyro = motionType == MoonBridge.LI_MOTION_TYPE_GYRO;
                    long periodNs = 1_000_000_000L / reportRateHz;
                    long due = gyro ? context.nextGyroReportNs : context.nextAccelReportNs;
                    if (due != 0 && now < due - MOTION_BURST_WINDOW_NS) {
                        return;
                    }
                    long next = Math.max(due, now - MOTION_BURST_WINDOW_NS) + periodNs;
                    if (gyro) {
                        context.nextGyroReportNs = next;
                    } else {
                        context.nextAccelReportNs = next;
                    }
                }
            }

            conn.sendControllerMotionEvent((byte)context.controllerNumber, motionType, motionX, motionY, motionZ);
        }
    }

    @Override
    public void reportControllerTouch(int controllerId, byte touchpadIndex, byte eventType, int pointerId,
                                      float x, float y, float pressure) {
        synchronized (controllerMaskLock) {
            if (stopped) {
                return;
            }
            GenericControllerContext context = usbDeviceContexts.get(controllerId);
            if (context == null || suppressedForFocus(context)) {
                return;
            }

            // Reserve the controller number and announce the arrival first, as the state path does;
            // the first touch or battery notification can precede the first state report.
            assignControllerNumberIfNeeded(context);
            conn.sendControllerTouchEvent2((byte)context.controllerNumber, eventType, touchpadIndex, pointerId, x, y, pressure);
        }
    }

    @Override
    public void reportControllerBattery(int controllerId, byte batteryState, byte batteryPercentage) {
        synchronized (controllerMaskLock) {
            if (stopped) {
                return;
            }
            UsbDeviceContext context = usbDeviceContexts.get(controllerId);
            if (context == null) {
                return;
            }

            // Kept for a repeated arrival (auto-reconnect): the driver reports only changes
            context.batteryKnown = true;
            context.lastBatteryState = batteryState;
            context.lastBatteryPercentage = batteryPercentage;

            assignControllerNumberIfNeeded(context);
            conn.sendControllerBatteryEvent((byte)context.controllerNumber, batteryState, batteryPercentage);
        }
    }

    @Override
    public void reportControllerSteamAttributes(int controllerId, SteamControllerAttributes attributes) {
        synchronized (controllerMaskLock) {
            if (stopped || attributes == null) {
                return;
            }
            UsbDeviceContext context = usbDeviceContexts.get(controllerId);
            // BLE announces outside its lifetime lock. While that callback waits, the link
            // can retire and this ID can be assigned again. Only the currently cached
            // reading belongs to this context; the volatile getter takes no driver lock.
            if (context == null || context.device.getSteamAttributes() != attributes) {
                return;
            }
            if (!context.assignedControllerNumber) {
                // The arrival goes first on the same channel; sendControllerArrival() sends the
                // attributes the driver now holds right after it.
                assignControllerNumberIfNeeded(context);
                return;
            }
            conn.sendSteamControllerAttributesEvent((byte)context.controllerNumber, attributes);
        }
    }

    @Override
    public void deviceRemoved(AbstractController controller) {
        synchronized (controllerMaskLock) {
            if (stopped) {
                return;
            }
            UsbDeviceContext context = usbDeviceContexts.get(controller.getControllerId());
            if (context != null) {
                LimeLog.info("Removed controller: "+controller.getControllerId());
                releaseWaveformHaptics(context);
                releaseControllerNumber(context);
                context.destroy();
                usbDeviceContexts.remove(controller.getControllerId());
            }
        }
    }

    @Override
    public void deviceAdded(AbstractController controller) {
        synchronized (controllerMaskLock) {
            if (stopped || usbDeviceContexts.containsKey(controller.getControllerId())) {
                return;
            }

            // Publishing a listener and replaying the puck's attached slots can race
            // its reader's live arrival. Keep the first context and its host slot;
            // replacing it would strand that reservation and reset motion settings.
            // The lifecycle lock also makes stop() wait for this publication before
            // it destroys the contexts. A real removal permits a fresh arrival.
            UsbDeviceContext context = createUsbDeviceContextForDevice(controller);
            usbDeviceContexts.put(controller.getControllerId(), context);
        }
    }

    class GenericControllerContext {
        public int id;
        public boolean external;

        public int vendorId;
        public int productId;

        public float leftStickDeadzoneRadius;
        public float rightStickDeadzoneRadius;
        public float triggerDeadzone;
        // The ASUS Gamepad / ADT-1 30% trigger fixup applies; "Trigger dead zone" keeps at least that
        public boolean triggerDeadzoneQuirk;
        // "Trigger dead zone" is set (not Automatic): travel above it is stretched to full
        public boolean triggerDeadzoneRescale;

        public boolean assignedControllerNumber;
        public boolean reservedControllerNumber;
        public short controllerNumber;

        // This arrival advertised LI_CCAP_HAPTICS_PCM (wired DualSense voice coils)
        public volatile boolean advertisedHapticsPcm;
        // Nonzero: this arrival advertised LI_CCAP_PS_SPEAKER_PCM with this speaker owner
        public volatile long speakerOwner;

        // Scratch for reportControllerState (driver binder thread only).
        final Vector2d driverLeftStick = new Vector2d();
        final Vector2d driverRightStick = new Vector2d();

        public int inputMap = 0;
        public byte leftTrigger = 0x00;
        public byte rightTrigger = 0x00;
        public short rightStickX = 0x0000;
        public short rightStickY = 0x0000;
        public short leftStickX = 0x0000;
        public short leftStickY = 0x0000;

        public boolean mouseEmulationActive;
        public int mouseEmulationLastInputMap;
        public final int mouseEmulationReportPeriod = 50;

        public final Runnable mouseEmulationRunnable = new Runnable() {
            @Override
            public void run() {
                if (!mouseEmulationActive) {
                    return;
                }

                // Send mouse events from analog sticks
                if (prefConfig.analogStickForScrolling == PreferenceConfiguration.AnalogStickForScrolling.RIGHT) {
                    sendEmulatedMouseMove(leftStickX, leftStickY);
                    sendEmulatedMouseScroll(rightStickX, rightStickY);
                }
                else if (prefConfig.analogStickForScrolling == PreferenceConfiguration.AnalogStickForScrolling.LEFT) {
                    sendEmulatedMouseMove(rightStickX, rightStickY);
                    sendEmulatedMouseScroll(leftStickX, leftStickY);
                }
                else {
                    sendEmulatedMouseMove(leftStickX, leftStickY);
                    sendEmulatedMouseMove(rightStickX, rightStickY);
                }

                // Requeue the callback
                mainThreadHandler.postDelayed(this, mouseEmulationReportPeriod);
            }
        };

        public void toggleMouseEmulation() {
            mainThreadHandler.removeCallbacks(mouseEmulationRunnable);
            mouseEmulationActive = !mouseEmulationActive;
            Toast.makeText(activityContext, "Mouse emulation is: " + (mouseEmulationActive ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();

            if (mouseEmulationActive) {
                mainThreadHandler.postDelayed(mouseEmulationRunnable, mouseEmulationReportPeriod);
            }
        }

        public void destroy() {
            mouseEmulationActive = false;
            mainThreadHandler.removeCallbacks(mouseEmulationRunnable);
        }

        public void sendControllerArrival() {}
    }

    class InputDeviceContext extends GenericControllerContext {
        public String name;
        public VibratorManager vibratorManager;
        public Vibrator vibrator;
        public boolean quadVibrators;
        public short lowFreqMotor, highFreqMotor;
        public short leftTriggerMotor, rightTriggerMotor;

        // The motor amplitudes last sent to the vibratorManager (-1 = none yet), and when
        public long lastSentRumbleState = -1;
        // Claimed the voice coils for rumble (Rumble feel = Haptic, wired DualSense)
        public volatile boolean voiceCoilRumble;
        public long lastSentRumbleTimeMs;

        public SensorManager sensorManager;
        public SensorEventListener gyroListener;
        public short gyroReportRateHz;
        public SensorEventListener accelListener;
        public short accelReportRateHz;

        public InputDevice inputDevice;

        public boolean hasRgbLed;
        public LightsManager.LightsSession lightsSession;
        public int ledArgbValue;

        // These are BatteryState values, not Moonlight values
        public int lastReportedBatteryStatus;
        public float lastReportedBatteryCapacity;

        public int leftStickXAxis = -1;
        public int leftStickYAxis = -1;

        public int rightStickXAxis = -1;
        public int rightStickYAxis = -1;

        public int leftTriggerAxis = -1;
        public int rightTriggerAxis = -1;
        public boolean triggersIdleNegative;
        public boolean leftTriggerAxisUsed, rightTriggerAxisUsed;

        public int hatXAxis = -1;
        public int hatYAxis = -1;
        public boolean hatXAxisUsed, hatYAxisUsed;

        int activeTouchpadPointers;
        InputDevice.MotionRange touchpadXRange;
        InputDevice.MotionRange touchpadYRange;
        InputDevice.MotionRange touchpadPressureRange;

        public boolean isNonStandardDualShock4;
        public boolean usesLinuxGamepadStandardFaceButtons;
        public boolean isHidGenericDualSense;
        public boolean rightStickXAxisUsed, rightStickYAxisUsed;
        public boolean isNonStandardXboxBtController;
        public boolean isServal;
        public boolean backIsStart;
        public boolean modeIsSelect;
        public boolean searchIsMode;
        public boolean ignoreBack;
        public boolean hasJoystickAxes;
        public boolean pendingExit;
        public boolean isDualShockStandaloneTouchpad;

        public int emulatingButtonFlags = 0;
        public boolean hasSelect;
        public boolean hasMode;
        public boolean hasPaddles;
        public boolean hasShare;
        public boolean needsClickpadEmulation;

        // Used for OUYA bumper state tracking since they force all buttons
        // up when the OUYA button goes down. We watch the last time we get
        // a bumper up and compare that to our maximum delay when we receive
        // a Start button press to see if we should activate one of our
        // emulated button combos.
        public long lastLbUpTime = 0;
        public long lastRbUpTime = 0;

        public long startDownTime = 0;

        public final Runnable batteryStateUpdateRunnable = new Runnable() {
            @Override
            public void run() {
                sendControllerBatteryPacket(InputDeviceContext.this);

                // Only poll SHIELD controllers, whose battery state comes from SceManager.
                // Polling InputDevice.getBatteryState() can stall input system-wide on some
                // devices, so other controllers only report their battery state on arrival.
                if (sceManager.isRecognizedDevice(inputDevice)) {
                    backgroundThreadHandler.postDelayed(this, BATTERY_RECHECK_INTERVAL_MS);
                }
            }
        };

        public final Runnable enableSensorRunnable = new Runnable() {
            @Override
            public void run() {
                // Turn back on any sensors that should be reporting but are currently unregistered
                if (accelReportRateHz != 0 && accelListener == null) {
                    handleSetMotionEventState(controllerNumber, MoonBridge.LI_MOTION_TYPE_ACCEL, accelReportRateHz);
                }
                if (gyroReportRateHz != 0 && gyroListener == null) {
                    handleSetMotionEventState(controllerNumber, MoonBridge.LI_MOTION_TYPE_GYRO, gyroReportRateHz);
                }
            }
        };

        public final Runnable setLedStateRunnable = new Runnable() {
            @TargetApi(Build.VERSION_CODES.S)
            @Override
            public void run() {
                try {
                    LightState lightState = new LightState.Builder().setColor(ledArgbValue).build();

                    // Set the RGB value for each RGB-controllable LED on the device
                    boolean hasRgbLight = false;
                    LightsRequest.Builder lightsRequestBuilder = new LightsRequest.Builder();
                    for (Light light : inputDevice.getLightsManager().getLights()) {
                        if (light.hasRgbControl()) {
                            lightsRequestBuilder.addLight(light, lightState);
                            hasRgbLight = true;
                        }
                    }

                    if (hasRgbLight) {
                        // Create a new light session if one doesn't already exist
                        if (lightsSession == null) {
                            lightsSession = inputDevice.getLightsManager().openSession();
                        }

                        // Apply the LED changes
                        lightsSession.requestLights(lightsRequestBuilder.build());
                    }
                } catch (RuntimeException e) {
                    LimeLog.warning("Failed to update controller LED state: " + e.getMessage());
                }
            }
        };

        @Override
        public void destroy() {
            super.destroy();

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && vibratorManager != null) {
                vibratorManager.cancel();
            }
            else if (vibrator != null) {
                vibrator.cancel();
            }

            backgroundThreadHandler.removeCallbacks(enableSensorRunnable);
            backgroundThreadHandler.removeCallbacks(setLedStateRunnable);

            if (gyroListener != null) {
                sensorManager.unregisterListener(gyroListener);
            }
            if (accelListener != null) {
                sensorManager.unregisterListener(accelListener);
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (lightsSession != null) {
                    try {
                        lightsSession.close();
                    } catch (RuntimeException e) {
                        LimeLog.warning("Error closing LightsSession: " + e.getMessage());
                    }
                }
            }

            backgroundThreadHandler.removeCallbacks(batteryStateUpdateRunnable);
        }

        @Override
        public void sendControllerArrival() {
            byte type;
            switch (inputDevice.getVendorId()) {
                case 0x045e: // Microsoft
                    type = MoonBridge.LI_CTYPE_XBOX;
                    break;
                case 0x054c: // Sony
                    type = MoonBridge.LI_CTYPE_PS;
                    break;
                case 0x057e: // Nintendo
                    type = MoonBridge.LI_CTYPE_NINTENDO;
                    break;
                default:
                    // Consult SDL's controller type list to see if it knows
                    type = MoonBridge.guessControllerType(inputDevice.getVendorId(), inputDevice.getProductId());
                    break;
            }

            int supportedButtonFlags = 0;
            for (Map.Entry<Integer, Integer> entry : ANDROID_TO_LI_BUTTON_MAP.entrySet()) {
                if (inputDevice.hasKeys(entry.getKey())[0]) {
                    supportedButtonFlags |= entry.getValue();
                }
            }

            // Add non-standard button flags that may not be mapped in the Android kl file
            if (hasPaddles) {
                supportedButtonFlags |=
                        ControllerPacket.PADDLE1_FLAG |
                        ControllerPacket.PADDLE2_FLAG |
                        ControllerPacket.PADDLE3_FLAG |
                        ControllerPacket.PADDLE4_FLAG;
            }
            if (hasShare) {
                supportedButtonFlags |= ControllerPacket.MISC_FLAG;
            }

            if (getMotionRangeForJoystickAxis(inputDevice, MotionEvent.AXIS_HAT_X) != null) {
                supportedButtonFlags |= ControllerPacket.LEFT_FLAG | ControllerPacket.RIGHT_FLAG;
            }
            if (getMotionRangeForJoystickAxis(inputDevice, MotionEvent.AXIS_HAT_Y) != null) {
                supportedButtonFlags |= ControllerPacket.UP_FLAG | ControllerPacket.DOWN_FLAG;
            }

            short capabilities = 0;

            // Most of the advanced InputDevice capabilities came in Android S
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (quadVibrators) {
                    capabilities |= MoonBridge.LI_CCAP_RUMBLE | MoonBridge.LI_CCAP_TRIGGER_RUMBLE;
                }
                else if (vibratorManager != null || vibrator != null) {
                    capabilities |= MoonBridge.LI_CCAP_RUMBLE;
                }

                // Calling InputDevice.getBatteryState() to see if a battery is present
                // performs a Binder transaction that can cause ANRs on some devices.
                // To avoid this, we will just claim we can report battery state for all
                // external gamepad devices on Android S. If it turns out that no battery
                // is actually present, we'll just report unknown battery state to the host.
                if (external) {
                    capabilities |= MoonBridge.LI_CCAP_BATTERY_STATE;
                }

                if (hasRgbLed) {
                    capabilities |= MoonBridge.LI_CCAP_RGB_LED;
                }
            }

            // Report analog triggers if we have at least one trigger axis
            if (leftTriggerAxis != -1 || rightTriggerAxis != -1) {
                capabilities |= MoonBridge.LI_CCAP_ANALOG_TRIGGERS;
            }

            // Report sensors if the input device has them or we're using built-in sensors for a built-in controller
            if (sensorManager != null && sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null) {
                capabilities |= MoonBridge.LI_CCAP_ACCEL;
            }
            if (sensorManager != null && sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null) {
                capabilities |= MoonBridge.LI_CCAP_GYRO;
            }

            byte reportedType;
            if (type != MoonBridge.LI_CTYPE_PS && sensorManager != null) {
                // Override the detected controller type if we're emulating motion sensors on an Xbox controller
                Toast.makeText(activityContext, activityContext.getResources().getText(R.string.toast_controller_type_changed), Toast.LENGTH_LONG).show();
                reportedType = MoonBridge.LI_CTYPE_UNKNOWN;

                // Remember that we should enable the clickpad emulation combo (Select+LB) for this device
                needsClickpadEmulation = true;
            }
            else {
                // Report the true type to the host PC if we're not emulating motion sensors
                reportedType = type;
            }

            // We can perform basic rumble with any vibrator
            if (vibrator != null) {
                capabilities |= MoonBridge.LI_CCAP_RUMBLE;
            }

            // Shield controllers use special APIs for rumble and battery state
            if (sceManager.isRecognizedDevice(inputDevice)) {
                capabilities |= MoonBridge.LI_CCAP_RUMBLE | MoonBridge.LI_CCAP_BATTERY_STATE;
            }

            if ((inputDevice.getSources() & InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD) {
                capabilities |= MoonBridge.LI_CCAP_TOUCHPAD;

                // Use the platform API or internal heuristics to determine if this has a clickpad
                if (hasButtonUnderTouchpad(inputDevice, type)) {
                    supportedButtonFlags |= ControllerPacket.TOUCHPAD_FLAG;
                }
            }

            if (claimWaveformHaptics(this)) {
                capabilities |= MoonBridge.LI_CCAP_HAPTICS_PCM;
            }
            claimVoiceCoilRumble(this);

            sendArrival(this, reportedType, supportedButtonFlags, capabilities);

            // After reporting arrival to the host, send initial battery state (and begin monitoring
            // for SHIELD controllers). A repeated arrival (auto-reconnect) reports the battery to
            // the new host session again and keeps at most a single polling loop.
            lastReportedBatteryStatus = -1;
            backgroundThreadHandler.removeCallbacks(batteryStateUpdateRunnable);
            backgroundThreadHandler.post(batteryStateUpdateRunnable);
        }

        public void migrateContext(InputDeviceContext oldContext) {
            // Take ownership of the sensor and light sessions
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                this.lightsSession = oldContext.lightsSession;
                oldContext.lightsSession = null;
            }
            this.ledArgbValue = oldContext.ledArgbValue;
            this.gyroReportRateHz = oldContext.gyroReportRateHz;
            this.accelReportRateHz = oldContext.accelReportRateHz;

            // Don't release the controller number, because we will carry it over if it is present.
            // We also want to make sure the change is invisible to the host PC to avoid an add/remove
            // cycle for the gamepad which may break some games.
            oldContext.destroy();

            // Copy over existing controller number state
            this.assignedControllerNumber = oldContext.assignedControllerNumber;
            this.reservedControllerNumber = oldContext.reservedControllerNumber;
            this.controllerNumber = oldContext.controllerNumber;
            this.advertisedHapticsPcm = oldContext.advertisedHapticsPcm;
            this.speakerOwner = oldContext.speakerOwner;
            this.voiceCoilRumble = oldContext.voiceCoilRumble;
            oldContext.voiceCoilRumble = false;
            synchronized (waveformHapticsLock) {
                if (voiceCoilOwner == oldContext) {
                    // The old context's motors were stopped (destroy above); keep the coils
                    voiceCoilOwner = this;
                }
            }

            // We may have set this device to use the built-in sensor manager. If so, do that again.
            if (oldContext.sensorManager == deviceSensorManager) {
                this.sensorManager = deviceSensorManager;
            }

            // Copy state initialized in reportControllerArrival()
            this.needsClickpadEmulation = oldContext.needsClickpadEmulation;

            // Re-enable sensors on the new context
            enableSensors();

            // Refresh the LED state if it's set. We don't know if there was a pending LED state
            // callback when the context was migrated, so we'll reset it just to be safe.
            if (this.lightsSession != null) {
                backgroundThreadHandler.post(setLedStateRunnable);
            }

            // Refresh battery state (and start polling again for SHIELD controllers)
            backgroundThreadHandler.post(batteryStateUpdateRunnable);
        }

        public void disableSensors() {
            // Stop any pending enablement
            backgroundThreadHandler.removeCallbacks(enableSensorRunnable);

            // Unregister all sensor listeners
            if (gyroListener != null) {
                sensorManager.unregisterListener(gyroListener);
                gyroListener = null;

                // Send a gyro event to ensure the virtual controller is stationary
                conn.sendControllerMotionEvent((byte) controllerNumber, MoonBridge.LI_MOTION_TYPE_GYRO, 0.f, 0.f, 0.f);
            }
            if (accelListener != null) {
                sensorManager.unregisterListener(accelListener);
                accelListener = null;

                // We leave the acceleration as-is to preserve the attitude of the controller
            }
        }

        public void enableSensors() {
            // We allow 1 second for the input device to settle before re-enabling sensors.
            // Pointer capture can cause the input device to change, which can cause
            // InputDeviceSensorManager to crash due to missing null checks on the InputDevice.
            backgroundThreadHandler.postDelayed(enableSensorRunnable, 1000);
        }
    }

    class UsbDeviceContext extends GenericControllerContext {
        public AbstractController device;
        public volatile short gyroReportRateHz;
        public volatile short accelReportRateHz;
        // Driver-fed deadlines are guarded by this context.
        public long nextGyroReportNs, nextAccelReportNs;

        // Last battery report of the driver (guarded by controllerMaskLock)
        public boolean batteryKnown;
        public byte lastBatteryState, lastBatteryPercentage;

        @Override
        public void destroy() {
            super.destroy();

            // Motors off: the host's last rumble or Steam haptic would otherwise keep
            // running on a driver-fed controller after the stream ended (until the
            // activity is destroyed, or indefinitely with an unlimited rumble hold).
            if (device != null) {
                device.rumble((short) 0, (short) 0);
                device.rumbleTriggers((short) 0, (short) 0);
            }
        }

        @Override
        public void sendControllerArrival() {
            short capabilities = device.getCapabilities();
            if (claimWaveformHaptics(this)) {
                capabilities |= MoonBridge.LI_CCAP_HAPTICS_PCM;
            }
            sendArrival(this, device.getType(), device.getSupportedButtonFlags(), capabilities);

            // A Steam Controller's firmware attributes follow the arrival on the same channel when
            // the driver has read them already; otherwise the driver reports them when its read
            // finishes (reportControllerSteamAttributes) and the host applies them late.
            SteamControllerAttributes attributes = device.getSteamAttributes();
            if (attributes != null && (device.getCapabilities() & MoonBridge.LI_CCAP_STEAM_ATTRIBUTES) != 0) {
                conn.sendSteamControllerAttributesEvent((byte)controllerNumber, attributes);
            }

            // A repeated arrival (auto-reconnect): the new host session gets the battery again
            if (batteryKnown) {
                conn.sendControllerBatteryEvent((byte)controllerNumber, lastBatteryState, lastBatteryPercentage);
            }
        }
    }
}

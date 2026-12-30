package livekit.org.webrtc;

import android.content.Context;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.TotalCaptureResult;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.util.Range;
import android.util.Rational;
import android.view.Surface;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * WebRTC's Camera2 capturer, with the camera told to look after a face in poor light.
 *
 * WebRTC's own session asks the camera for very little: a fixed frame rate range,
 * auto exposure, autofocus. In a dim room that is a dark, grainy face - the camera
 * holds 30 frames a second and so cannot leave the shutter open any longer, and it
 * meters the whole picture, so a bright window behind the person darkens them.
 *
 * Once each session is up, this sends the camera a request of its own:
 *
 * - **15-30 fps**, not a fixed 30: in good light it still runs at 30, in a dim room
 *   it slows to let in up to twice the light per frame.
 * - **Face priority**: exposure is measured on the face, not the background.
 * - **0 to +0.5 EV**, by how dark the room is - nothing in good light. More than
 *   that was gain, not light: the shutter is already as long as 15 fps allows, so
 *   the camera met a bigger EV ask by turning up ISO, and the face came out grainy.
 *   None at all under Low Light Boost, which brightens by itself.
 * - **Low Light Boost** on Android 15 and later, where the camera offers it.
 * - **Anti-banding AUTO**, so mains lighting at 50 Hz or 60 Hz does not roll.
 * - **Noise reduction** at HIGH_QUALITY, else FAST, where the camera offers them.
 *
 * Each of these is only asked for when the camera says it supports it. If the
 * camera fails the request anyway, the session falls back to a plain one and then
 * to WebRTC's own - a darker picture is better than no picture.
 *
 * In this package because WebRTC's session types are package-private: overriding
 * [#createCameraSession] means naming them. Everything else is reached by name,
 * defensively, and any surprise leaves WebRTC's request exactly as it was.
 */
public class TunedCamera2Capturer extends Camera2Capturer {

    private static final String TAG = "TunedCamera";

    /**
     * Exposure lift at full darkness, in stops; none in good light. Was 0.3, which
     * rounded down to nothing on a camera that moves in thirds or halves of a stop.
     */
    private static final double EV_DARK_MAX = 0.5;

    /** How far the darkness has to move before the camera is asked again. */
    private static final float LOW_LIGHT_STEP = 0.25f;

    /**
     * The least time between two requests to one camera. Each new request makes
     * the camera settle its exposure again, and a run of them is a picture that
     * pumps brighter and darker.
     */
    private static final long REAPPLY_COOLDOWN_MS = 2_500L;

    /** How dark the room is, 0 (fine) to 1 (very dark) - see {@link #setLowLight}. */
    private static volatile float lowLight = 0f;

    /** Capturers with a tuned session, so a change of light reaches them. */
    private static final Set<TunedCamera2Capturer> live =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    /** The current session, as much of it as a new request needs. */
    private volatile Tuned tuned;

    private static final class Tuned {
        CameraDevice device;
        CameraCaptureSession capture;
        Surface surface;
        CameraCharacteristics chars;
        Handler handler;
        Range<Integer> webrtcRange;
        CameraCaptureSession.CaptureCallback watcher;
        /** 0 tuned, 1 plain, 2 WebRTC's: a session that stepped down stays down. */
        volatile int step = 0;
        /** When this session was last sent a request. Camera thread only. */
        long lastSent = 0L;
        /** A request is waiting out the cooldown. Camera thread only. */
        boolean waiting = false;
    }

    /**
     * How dark the room is, from the light sensor: 0 is fine, 1 is very dark.
     *
     * The camera is asked for more exposure the darker it is, up to
     * {@link #EV_DARK_MAX}. Re-sent only for a real change - {@link #LOW_LIGHT_STEP}
     * or more, or back to none - and never sooner than {@link #REAPPLY_COOLDOWN_MS}
     * after the last, since each new request makes the camera settle its exposure
     * again.
     */
    public static void setLowLight(float level) {
        float clamped = Math.max(0f, Math.min(1f, level));
        boolean backToNone = clamped == 0f && lowLight != 0f;
        if (!backToNone && Math.abs(clamped - lowLight) < LOW_LIGHT_STEP) return;
        lowLight = clamped;
        TunedCamera2Capturer[] all;
        synchronized (live) {
            all = live.toArray(new TunedCamera2Capturer[0]);
        }
        for (TunedCamera2Capturer c : all) c.reapply();
    }

    private void reapply() {
        final Tuned t = tuned;
        if (t == null || t.step != 0) return;
        t.handler.post(() -> {
            if (tuned != t || t.step != 0 || t.waiting) return;
            long wait = t.lastSent + REAPPLY_COOLDOWN_MS - SystemClock.uptimeMillis();
            if (wait <= 0) {
                send(t);
                return;
            }
            // Too soon after the last: sent once the cooldown is over, with
            // whatever the level is by then - changes in between fold into it.
            t.waiting = true;
            t.handler.postDelayed(() -> {
                t.waiting = false;
                send(t);
            }, wait);
        });
    }

    /** On the camera thread: the tuned request, at today's level, if still wanted. */
    private void send(Tuned t) {
        if (tuned != t || t.step != 0) return;
        try {
            t.capture.setRepeatingRequest(
                    build(t.device, t.surface, t.chars, t.webrtcRange, true), t.watcher, t.handler);
            t.lastSent = SystemClock.uptimeMillis();
        } catch (Throwable ignored) {
            // The session closed in between: the next one is tuned afresh.
        }
    }

    /** The slowest frame rate asked for in the dark. */
    private static final int MIN_FPS = 15;

    /** Failed frames, before anything good, that make a request count as refused. */
    private static final int REFUSED_AFTER = 3;

    /** Android 15's CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY. */
    private static final int AE_MODE_LOW_LIGHT_BOOST = 6;

    public TunedCamera2Capturer(
            Context context,
            String cameraName,
            CameraVideoCapturer.CameraEventsHandler eventsHandler) {
        super(context, cameraName, eventsHandler);
    }

    @Override
    protected void createCameraSession(
            final CameraSession.CreateSessionCallback createSessionCallback,
            CameraSession.Events events,
            Context applicationContext,
            SurfaceTextureHelper surfaceTextureHelper,
            String cameraName,
            int width,
            int height,
            int framerate) {
        super.createCameraSession(
                new CameraSession.CreateSessionCallback() {
                    @Override
                    public void onDone(CameraSession session) {
                        // On the camera thread, with WebRTC's repeating request already
                        // running - so the picture is there before this touches it.
                        try {
                            tune(session);
                        } catch (Throwable t) {
                            Log.w(TAG, "Could not tune the camera; keeping WebRTC's request", t);
                        }
                        createSessionCallback.onDone(session);
                    }

                    @Override
                    public void onFailure(CameraSession.FailureType failureType, String error) {
                        createSessionCallback.onFailure(failureType, error);
                    }
                },
                events,
                applicationContext,
                surfaceTextureHelper,
                cameraName,
                width,
                height,
                framerate);
    }

    private static Object field(Object owner, String name) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    private void tune(CameraSession session) throws Exception {
        if (!(session instanceof Camera2Session)) return;
        // Not on Samsung. There the tuned request turned the picture dark half a
        // second in - bright on WebRTC's request, then dark the moment this one
        // replaced it - while the build before this capturer, on WebRTC's request
        // alone, was fine on the same phone. WebRTC's request is left as it is;
        // the Light slider still brightens, after the fact, in CameraFilter.
        if ("samsung".equalsIgnoreCase(Build.MANUFACTURER)) {
            Log.i(TAG, "Samsung: keeping WebRTC's own camera request");
            return;
        }
        final CameraDevice device = (CameraDevice) field(session, "cameraDevice");
        final CameraCaptureSession capture = (CameraCaptureSession) field(session, "captureSession");
        final Surface surface = (Surface) field(session, "surface");
        final CameraCharacteristics chars = (CameraCharacteristics) field(session, "cameraCharacteristics");
        final Handler handler = (Handler) field(session, "cameraThreadHandler");
        final int fpsUnit = (Integer) field(session, "fpsUnitFactor");
        final CameraEnumerationAndroid.CaptureFormat format =
                (CameraEnumerationAndroid.CaptureFormat) field(session, "captureFormat");
        if (device == null || capture == null || surface == null || chars == null || format == null) {
            return;
        }
        final Range<Integer> webrtcRange = new Range<>(
                format.framerate.min / fpsUnit, format.framerate.max / fpsUnit);

        final Tuned t = new Tuned();
        t.device = device;
        t.capture = capture;
        t.surface = surface;
        t.chars = chars;
        t.handler = handler;
        t.webrtcRange = webrtcRange;

        final CaptureRequest full = build(device, surface, chars, webrtcRange, true);
        final CaptureRequest plain = build(device, surface, chars, webrtcRange, false);

        // Asked for, and watched: a camera that accepts the request and then fails
        // every frame of it would otherwise leave the call frozen. A few failures
        // before any success, and it steps down - first to the plain request, then
        // to WebRTC's.
        t.watcher = new CameraCaptureSession.CaptureCallback() {
            private int failed = 0;
            private boolean good = false;

            @Override
            public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult result) {
                good = true;
            }

            @Override
            public void onCaptureFailed(CameraCaptureSession s, CaptureRequest r, CaptureFailure failure) {
                if (good) return;
                if (++failed < REFUSED_AFTER) return;
                failed = 0;
                try {
                    if (t.step == 0) {
                        t.step = 1;
                        Log.w(TAG, "Camera refused the tuned request; trying a plain one");
                        s.setRepeatingRequest(plain, this, handler);
                    } else if (t.step == 1) {
                        t.step = 2;
                        Log.w(TAG, "Camera refused the plain request too; back to WebRTC's");
                        s.setRepeatingRequest(
                                build(device, surface, chars, webrtcRange, false, false), null, handler);
                    }
                } catch (Throwable e) {
                    Log.w(TAG, "Could not step the camera request down", e);
                }
            }
        };
        tuned = t;
        live.add(this);
        capture.setRepeatingRequest(full, t.watcher, handler);
        t.lastSent = SystemClock.uptimeMillis();
        Log.i(TAG, "Camera tuned for faces in low light (dark=" + lowLight + ")");
    }

    private CaptureRequest build(
            CameraDevice device,
            Surface surface,
            CameraCharacteristics chars,
            Range<Integer> webrtcRange,
            boolean extras) throws Exception {
        return build(device, surface, chars, webrtcRange, extras, true);
    }

    private CaptureRequest build(
            CameraDevice device,
            Surface surface,
            CameraCharacteristics chars,
            Range<Integer> webrtcRange,
            boolean extras,
            boolean adaptiveFps) throws Exception {
        CaptureRequest.Builder b = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
        b.addTarget(surface);

        b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                adaptiveFps ? adaptiveRange(chars, webrtcRange) : webrtcRange);
        b.set(CaptureRequest.CONTROL_AE_LOCK, false);
        boolean boost = extras && lowLightBoost(chars);
        b.set(CaptureRequest.CONTROL_AE_MODE,
                boost ? AE_MODE_LOW_LIGHT_BOOST : CaptureRequest.CONTROL_AE_MODE_ON);

        // Focus and stabilisation as WebRTC sets them, so nothing it chose is lost.
        int[] af = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        if (has(af, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
        }
        int[] ois = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
        int[] eis = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES);
        if (has(ois, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON);
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
        } else if (has(eis, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)) {
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON);
        }

        if (extras) {
            // Exposure measured on the face rather than the whole frame.
            int[] scenes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES);
            if (has(scenes, CaptureRequest.CONTROL_SCENE_MODE_FACE_PRIORITY)) {
                b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_USE_SCENE_MODE);
                b.set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_FACE_PRIORITY);
            }
            // Mains lighting flickers at twice its frequency - 100 Hz on 50 Hz
            // mains, 120 Hz on 60 Hz. AUTO lets the camera find which and keep
            // its exposure in step, so the picture does not roll or shimmer.
            int[] banding = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES);
            if (has(banding, CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO)) {
                b.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE,
                        CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO);
            }
            // The camera's own noise reduction, the best it offers - before the
            // picture is compressed, which is the cheapest place to remove grain.
            int[] nr = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
            if (has(nr, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)) {
                b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY);
            } else if (has(nr, CaptureRequest.NOISE_REDUCTION_MODE_FAST)) {
                b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST);
            }
            // A little brighter in the dark, in whole steps the camera accepts -
            // rounded down, so a camera with coarse steps never goes past the cap.
            // None under Low Light Boost: that already brightens, and asking for
            // more on top of it is the gain that turns into grain.
            Range<Integer> range = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
            Rational step = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
            if (range != null && step != null && step.doubleValue() > 0) {
                double ev = boost ? 0.0 : lowLight * EV_DARK_MAX;
                int steps = Math.max(0, (int) Math.floor(ev / step.doubleValue()));
                b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, range.clamp(steps));
            }
        }
        return b.build();
    }

    /**
     * 15-30 where the camera offers it, and WebRTC's own range where it does not.
     *
     * Not lower than 15. A floor of 10 brightened a dark room a little and made
     * the call visibly stutter - the OPPO sent ten frames a second all evening -
     * and a smooth picture that is slightly darker is the better call.
     */
    private static Range<Integer> adaptiveRange(CameraCharacteristics chars, Range<Integer> webrtcRange) {
        Range<Integer>[] ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges == null) return webrtcRange;
        int top = webrtcRange.getUpper();
        Range<Integer> best = null;
        for (Range<Integer> r : ranges) {
            if (r.getUpper() != top || r.getLower() < MIN_FPS) continue;
            if (best == null || r.getLower() < best.getLower()) best = r;
        }
        return best != null ? best : webrtcRange;
    }

    private static boolean lowLightBoost(CameraCharacteristics chars) {
        if (Build.VERSION.SDK_INT < 35) return false;
        int[] modes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES);
        return has(modes, AE_MODE_LOW_LIGHT_BOOST);
    }

    private static boolean has(int[] values, int wanted) {
        if (values == null) return false;
        for (int v : values) if (v == wanted) return true;
        return false;
    }
}

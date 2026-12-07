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
 * - **+0.4 EV**: a little brighter than the camera's own guess.
 * - **Low Light Boost** on Android 15 and later, where the camera offers it.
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

    /** Exposure lift in good light, in stops. */
    private static final double EV_BOOST = 0.4;

    /** Further lift at full darkness, in stops: up to +1.0 EV in all. */
    private static final double EV_DARK_EXTRA = 0.6;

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
    }

    /**
     * How dark the room is, from the light sensor: 0 is fine, 1 is very dark.
     *
     * The camera is asked for more exposure the darker it is, on top of the
     * steady +0.4 EV. Re-sent only for a real change, since each new request makes
     * the camera settle its exposure again.
     */
    public static void setLowLight(float level) {
        float clamped = Math.max(0f, Math.min(1f, level));
        if (Math.abs(clamped - lowLight) < 0.1f) return;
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
            if (tuned != t || t.step != 0) return;
            try {
                t.capture.setRepeatingRequest(
                        build(t.device, t.surface, t.chars, t.webrtcRange, true), t.watcher, t.handler);
            } catch (Throwable ignored) {
                // The session closed in between: the next one is tuned afresh.
            }
        });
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
        b.set(CaptureRequest.CONTROL_AE_MODE,
                extras && lowLightBoost(chars)
                        ? AE_MODE_LOW_LIGHT_BOOST
                        : CaptureRequest.CONTROL_AE_MODE_ON);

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
            // A little brighter than the camera's own guess, in whole steps it accepts.
            Range<Integer> range = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
            Rational step = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
            if (range != null && step != null && step.doubleValue() > 0) {
                double ev = EV_BOOST + lowLight * EV_DARK_EXTRA;
                int steps = (int) Math.round(ev / step.doubleValue());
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

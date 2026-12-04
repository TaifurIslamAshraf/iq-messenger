package com.iqsocial.iq_message.data.call;

import android.content.Context;
import android.hardware.camera2.CameraManager;
import androidx.annotation.NonNull;
import io.livekit.android.room.track.CameraPosition;
import io.livekit.android.room.track.LocalVideoTrackOptions;
import io.livekit.android.room.track.video.Camera2CapturerWithSize;
import io.livekit.android.room.track.video.CameraCapturerUtils;
import io.livekit.android.room.track.video.CameraEventsDispatchHandler;
import livekit.org.webrtc.Camera2Enumerator;
import livekit.org.webrtc.CameraEnumerator;
import livekit.org.webrtc.TunedCamera2Capturer;
import livekit.org.webrtc.VideoCapturer;

/**
 * Hands LiveKit the camera capturer that looks after faces in poor light - see
 * {@link TunedCamera2Capturer}.
 *
 * Registered with LiveKit rather than used by hand, so every way a camera track is
 * made - the call starting, the camera turned back on, a share ending - gets it
 * without each having to ask. Version 3, above LiveKit's own Camera2 (2), so it is
 * chosen first; underneath it is the same Camera2, wrapped the same way, and a
 * phone without Camera2 falls through to LiveKit's Camera1 as before.
 *
 * In Java because the wrapper LiveKit puts round a Camera2 capturer is `internal`
 * to its Kotlin module: public in the bytecode, out of reach from Kotlin.
 */
public final class TunedCameraProvider implements CameraCapturerUtils.CameraProvider {

    public static final TunedCameraProvider INSTANCE = new TunedCameraProvider();

    private static volatile boolean registered = false;

    private TunedCameraProvider() {}

    public static void register() {
        if (registered) return;
        registered = true;
        CameraCapturerUtils.INSTANCE.registerCameraProvider(INSTANCE);
    }

    @Override
    public int getCameraVersion() {
        return 3;
    }

    @NonNull
    @Override
    public CameraEnumerator provideEnumerator(@NonNull Context context) {
        return new Camera2Enumerator(context);
    }

    @NonNull
    @Override
    public VideoCapturer provideCapturer(
            @NonNull Context context,
            @NonNull LocalVideoTrackOptions options,
            @NonNull CameraEventsDispatchHandler eventsHandler) {
        CameraEnumerator enumerator = provideEnumerator(context);
        String device = pick(enumerator, options);
        if (device == null) throw new IllegalStateException("No camera to open");
        TunedCamera2Capturer capturer = new TunedCamera2Capturer(context, device, eventsHandler);
        CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        return new Camera2CapturerWithSize(capturer, manager, device, eventsHandler);
    }

    /** The camera asked for by id, else the one facing the way asked, else any. */
    private static String pick(CameraEnumerator enumerator, LocalVideoTrackOptions options) {
        String[] names = enumerator.getDeviceNames();
        String wanted = options.getDeviceId();
        if (wanted != null) {
            for (String n : names) if (n.equals(wanted)) return n;
        }
        CameraPosition position = options.getPosition();
        if (position != null) {
            for (String n : names) {
                boolean front = enumerator.isFrontFacing(n);
                if (position == CameraPosition.FRONT ? front : enumerator.isBackFacing(n)) return n;
            }
        }
        return names.length > 0 ? names[0] : null;
    }

    @Override
    public boolean isSupported(@NonNull Context context) {
        return Camera2Enumerator.isSupported(context);
    }
}

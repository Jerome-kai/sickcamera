import tempfile
import unittest
from pathlib import Path
from threading import Lock
from unittest.mock import Mock

import av
from PIL import Image

from imagegencam.controller import ImageGenCamController, RuntimeState
from imagegencam.opi_hw import UsbCamera
from imagegencam.video import VIDEO_RATES, VideoRecorder


class VideoTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.image = Image.new("RGB", (64, 48), "red")

    def test_all_rates_encode_one_second_and_publish_only_when_stopped(self):
        for fps in VIDEO_RATES:
            with self.subTest(fps=fps):
                recorder = VideoRecorder(self.root, self.image.size, fps)
                for i in range(fps):
                    recorder.write(self.image, 100 + i / fps)
                self.assertFalse(recorder.path.exists())
                recorder.close()
                with av.open(str(recorder.path)) as clip:
                    stream = clip.streams.video[0]
                    self.assertEqual(stream.codec_context.name, "h264")
                    self.assertEqual(stream.average_rate, fps)
                    self.assertEqual(stream.duration * stream.time_base, 1)
                    self.assertEqual(len(list(clip.decode(stream))), fps)

    def test_late_frames_preserve_elapsed_time(self):
        recorder = VideoRecorder(self.root, self.image.size, 60)
        recorder.write(self.image, 10.0)
        recorder.write(self.image, 10.5)
        recorder.close()
        with av.open(str(recorder.path)) as clip:
            self.assertEqual([frame.time for frame in clip.decode(video=0)], [0, 0.5])

    def test_empty_or_aborted_recordings_are_removed(self):
        recorder = VideoRecorder(self.root, self.image.size, 24)
        with self.assertRaisesRegex(RuntimeError, "No frames"):
            recorder.close()
        recorder = VideoRecorder(self.root, self.image.size, 24)
        recorder.write(self.image, 1.0)
        recorder.close(save=False)
        self.assertEqual(list(self.root.iterdir()), [])

    def test_buttons_change_rate_record_and_restore_preview(self):
        controller = ImageGenCamController.__new__(ImageGenCamController)
        controller.state = RuntimeState()
        controller.state_lock = Lock()
        controller.get_status_snapshot = lambda: {"mode": controller.state.mode}
        controller.magic_mode_active = controller.sleep_active = False
        controller.camera_access_lock = Lock()
        controller.frame_rate = 15
        controller.video_fps = 30
        controller.video_recorder = None
        controller.camera_rotation_degrees = 0
        controller.preview_size = self.image.size
        controller.project_root = self.root
        controller.picam2 = Mock()

        for event in ("ui_down", "ui_up", "ui_up", "shutter"):
            controller._handle_event(event)
        controller.picam2.set_frame_rate.assert_called_once_with(60, recording=True)
        controller._handle_event("ui_down")
        self.assertEqual(controller.video_fps, 60)
        controller.video_recorder.write(self.image, 1)
        controller._handle_event("shutter")
        controller.picam2.set_frame_rate.assert_called_with(15, recording=False)
        self.assertEqual(len(list((self.root / "data/videos").glob("*.mp4"))), 1)

    def test_usb_camera_rejects_low_device_rate_and_accepts_ntsc(self):
        camera = UsbCamera()
        camera._capture = Mock()
        camera._cv2 = Mock()
        camera._capture.get.return_value = 30
        with self.assertRaisesRegex(ValueError, "60 FPS unavailable"):
            camera.set_frame_rate(60, recording=True)
        camera._capture.get.return_value = 59.94
        camera.set_frame_rate(60, recording=True)
        self.assertTrue(camera._native_pacing)

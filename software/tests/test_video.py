import tempfile
import unittest
from pathlib import Path
from threading import Lock
from unittest.mock import Mock, patch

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

    def test_progress_uses_recording_timestamps_and_encoded_bytes(self):
        recorder = VideoRecorder(self.root, self.image.size, 24)
        self.assertEqual(recorder.progress(), "00:00  0.0 MiB")
        recorder.write(self.image, 5)
        recorder.write(self.image, 70)
        self.assertTrue(recorder.progress().startswith("01:05  "))
        self.assertGreater(recorder.encoded_bytes, 0)
        recorder.close()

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
        controller.video_write_lock = Lock()
        controller.frame_rate = 15
        controller.video_ai = False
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

    def test_physical_ai_toggle_snapshots_recipe_and_queues_only_after_stop(self):
        from imagegencam.job_store import PersistentJobStore

        controller = ImageGenCamController.__new__(ImageGenCamController)
        controller.state = RuntimeState(mode="video")
        controller.state_lock = Lock()
        controller.get_status_snapshot = lambda: {"mode": controller.state.mode}
        controller.sleep_active = controller.magic_mode_active = False
        controller.camera_access_lock = Lock()
        controller.video_write_lock = Lock()
        controller.frame_rate, controller.video_fps = 20, 24
        controller.video_recorder = None
        controller.video_ai = False
        controller.camera_rotation_degrees = 0
        controller.preview_size = self.image.size
        controller.project_root = self.root
        controller.picam2 = Mock()
        controller.max_pending_generations = 0
        controller.selected_prompt_index = 0
        controller.prompt_order = ["paint"]
        controller.prompt_entries = {"paint": {"title": "Paint", "body": "Oil paint"}}
        controller.image_editor = Mock(model="test-model", api_mode="chat")
        controller.generation_job_store = PersistentJobStore(self.root / "queue")
        controller._handle_event("ui_prompt")
        controller._handle_event("shutter")
        self.assertEqual(controller.generation_job_store.count(), 0)
        controller.video_recorder.write(self.image, 0)
        controller.image_editor.model = "other"
        controller.prompt_entries["paint"]["body"] = "Other style"
        controller._handle_event("shutter")
        _, payload = controller.generation_job_store.next_due_entry()
        self.assertEqual(payload["video"], {"fps": 24, "model": "test-model", "api": "chat"})
        self.assertEqual(payload["prompt_body"], "Oil paint")
        self.assertTrue((self.root / payload["capture_path"]).is_file())
        self.assertTrue(payload["generated_path"].endswith("-ai.mp4"))

    def test_stalled_sensor_restart_saves_playable_original(self):
        controller = ImageGenCamController.__new__(ImageGenCamController)
        controller.camera_access_lock = Lock()
        controller.video_write_lock = Lock()
        controller._show_text_screen = Mock()
        recorder = VideoRecorder(self.root, self.image.size, 24)
        controller.video_recorder = recorder
        recorder.write(self.image, 0)
        recorder.write(self.image, 1 / 24)
        with controller.camera_access_lock, patch("imagegencam.controller.os._exit") as restart, \
                patch("imagegencam.controller.logging.shutdown"):
            controller._fail_fast_camera_restart("sensor stalled")
        restart.assert_called_once_with(1)
        self.assertIsNone(controller.video_recorder)
        with av.open(str(recorder.path)) as clip:
            self.assertEqual(len(list(clip.decode(video=0))), 2)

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


class AIVideoTests(unittest.TestCase):
    def test_retry_reuses_completed_edits_and_preserves_source_timing(self):
        from imagegencam.ai_video import edit_clip

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = VideoRecorder(root, (64, 48), 24)
            for timestamp in (1.0, 1.125, 1.25):
                source.write(Image.new("RGB", (64, 48), "red"), timestamp)
            source.close()
            before = source.path.read_bytes()
            output = root / "result.mp4"
            editor = Mock(output_extension=".png")
            attempted = []

            def edit(original, prompt, target, reference_paths):
                self.assertEqual(prompt, "Make it blue")
                with Image.open(original) as photo:
                    self.assertGreater(photo.getpixel((10, 10))[0], 200)
                attempted.append(target.stem)
                if len(attempted) == 2:
                    raise OSError("offline")
                Image.new("RGB", (32, 24), "blue").save(target)

            editor.edit_image.side_effect = edit
            args = (source.path, output, root / "cache", 24, editor, "Make it blue")
            with self.assertRaises(OSError):
                edit_clip(*args)
            self.assertFalse(output.exists())
            edit_clip(*args)
            edit_clip(*args)
            self.assertEqual(attempted, ["0", "1", "1", "2"])
            self.assertEqual(source.path.read_bytes(), before)
            with av.open(str(output)) as clip:
                frames = list(clip.decode(video=0))
                self.assertEqual([f.time for f in frames], [0.0, 0.125, 0.25])
                self.assertEqual(frames[0].to_image().size, (64, 48))
                self.assertTrue(all(f.to_image().getpixel((10, 10))[2] > 200 for f in frames))

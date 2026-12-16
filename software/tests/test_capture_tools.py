from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Lock
from unittest import TestCase
from unittest.mock import Mock, patch

from PIL import Image

from imagegencam.config import SettingsStore, normalize_settings
from imagegencam.controller import HEIGHT, WIDTH, ImageGenCamController, RuntimeState


class CaptureToolsTests(TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        camera = self.camera = ImageGenCamController.__new__(ImageGenCamController)
        camera.state = RuntimeState()
        camera.state_lock = Lock()
        camera.latest_frame_lock = Lock()
        camera.settings_store = SettingsStore(Path(tmp.name) / "settings.json")
        camera.get_status_snapshot = lambda: {"mode": camera.state.mode}
        camera.sleep_active = camera.magic_mode_active = False
        camera.current_magic_prompt = None
        camera.direct_photo = True
        camera.prompt_order = ("test",)
        camera.prompt_entries = {"test": {"title": "Test"}}
        camera.selected_prompt_index = 0
        camera._take_direct_photo = Mock()
        camera._enqueue_generation_from_current_frame = Mock()
        camera._enqueue_magic_generation_from_current_frame = Mock()

    def test_tools_save_and_cancel_with_physical_controls(self):
        camera = self.camera
        for event in ("ui_prompt", "shutter", "ui_up", "ui_down", "ui_prompt"):
            camera._handle_event(event)
        saved = camera.settings_store.load()
        self.assertEqual(saved["photo_timer_seconds"], 3)
        self.assertEqual(saved["framing_grid"], 1)
        self.assertEqual(camera.state.mode, "preview")
        for event in ("ui_prompt", "shutter", "ui_up", "ui_down", "ui_album"):
            camera._handle_event(event)
        self.assertEqual(camera.settings_store.load(), saved)
        self.assertEqual(camera.state.photo_timer_seconds, 3)
        self.assertTrue(camera.state.framing_grid)
        camera._take_direct_photo.assert_not_called()
        self.assertEqual(normalize_settings({"photo_timer_seconds": 99})["photo_timer_seconds"], 0)
        self.assertEqual(normalize_settings({})["framing_grid"], 0)

    def test_timer_fires_once_through_each_existing_photo_path(self):
        camera = self.camera
        for seconds, direct, magic, action in (
            (3, True, False, camera._take_direct_photo),
            (5, False, False, camera._enqueue_generation_from_current_frame),
            (10, False, True, camera._enqueue_magic_generation_from_current_frame),
        ):
            camera.direct_photo = direct
            camera.magic_mode_active = magic
            camera.magic_prompt_pending = False
            camera.state.photo_timer_seconds = seconds
            with patch("imagegencam.controller.time.monotonic", return_value=50):
                camera._handle_event("shutter")
            camera._check_countdown(50 + seconds - .01)
            action.assert_not_called()
            camera._check_countdown(50 + seconds)
            camera._check_countdown(51 + seconds)
            action.assert_called_once_with()

    def test_cancel_or_leaving_preview_prevents_capture(self):
        camera = self.camera
        camera.state.photo_timer_seconds = 3
        camera._handle_event("shutter")
        camera._handle_event("shutter")
        self.assertEqual(camera.state.mode, "preview")
        camera._check_countdown(camera.countdown_end + 1)
        camera._handle_event("shutter")
        camera.state.mode = "wifi_setup"
        camera._check_countdown(camera.countdown_end + 1)
        camera._take_direct_photo.assert_not_called()

    def test_grid_and_countdown_are_preview_only(self):
        camera = self.camera
        camera.state.framing_grid = True
        camera.state.photo_timer_seconds = 5
        camera.latest_preview_frame = Image.new("RGB", (WIDTH, HEIGHT), "black")
        camera.latest_preview_frame_id = 1
        camera._build_display_preview_frame = lambda frame: frame.copy()
        camera._compose_preview_overlay = lambda frame: frame.copy()
        camera._render_to_display = Mock()
        camera.font_cache = {}
        camera.video_recorder = None
        camera.video_ai = False
        camera.video_fps = 30
        camera.video_message = ""
        camera._handle_event("shutter")
        for video in (False, True):
            if video:
                camera.state.mode = "video"
            camera._render_preview_frame(video=video)
            shown = camera._render_to_display.call_args.args[0]
            self.assertNotEqual(shown.getpixel((WIDTH // 3, HEIGHT // 2)), (0, 0, 0))
            self.assertIsNone(camera.latest_preview_frame.getbbox())
            self.assertIsNone(camera.latest_display_frame.getbbox())

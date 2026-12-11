from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Lock
from unittest import TestCase
from unittest.mock import Mock

from PIL import Image

from imagegencam.controller import ImageGenCamController, RuntimeState


class DirectPhotoTests(TestCase):
    def test_picker_and_shutter_save_source_to_album_offline(self):
        with TemporaryDirectory() as tmp:
            camera = ImageGenCamController.__new__(ImageGenCamController)
            camera.state = RuntimeState(mode="prompt_picker")
            camera.state_lock = Lock()
            camera.get_status_snapshot = lambda: {"mode": camera.state.mode}
            camera.sleep_active = camera.magic_mode_active = False
            camera.current_magic_prompt = None
            camera.prompt_order = ("paint",)
            camera.prompt_entries = {"paint": {"title": "Paint"}}
            camera.selected_prompt_index = 0
            camera.prompt_picker_index = 1
            camera.generated_root = Path(tmp)
            camera.gallery_paths = []
            camera.ready_unseen_count = 0
            camera.camera_rotation_degrees = 90
            camera.generation_job_store = Mock()
            camera.generation_job_store.count.return_value = 0
            camera._enqueue_generation_from_current_frame = Mock()
            camera._queue_magic_prompt_from_current_frame = Mock()
            preview = Image.new("RGB", (320, 240), "blue")
            source = Image.new("RGB", (80, 48), "red")
            camera._grab_capture_frames = lambda: (preview, source)

            camera._handle_event("ui_prompt")
            self.assertTrue(camera.direct_photo)
            camera._handle_event("magic_shutter")
            camera._handle_event("shutter")

            [saved] = camera._load_generated_gallery_paths()
            self.assertEqual(camera.gallery_paths, [saved])
            with Image.open(saved) as photo:
                self.assertEqual(photo.size, (48, 80))
                self.assertGreater(photo.getpixel((0, 0))[0], 250)
            camera._enqueue_generation_from_current_frame.assert_not_called()
            camera._queue_magic_prompt_from_current_frame.assert_not_called()
            camera._enter_prompt_picker()
            camera._scroll_prompt_picker(1)
            camera._select_prompt_from_picker()
            self.assertFalse(camera.direct_photo)
            camera._handle_event("shutter")
            camera._enqueue_generation_from_current_frame.assert_called_once()

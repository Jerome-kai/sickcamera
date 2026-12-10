"""Apply the photo editor to a finished clip, retaining paid edits across retries."""
import shutil
from pathlib import Path

from PIL import Image

from .video import VideoRecorder


def edit_clip(source: Path, output: Path, cache: Path, fps: int, editor, prompt: str,
              references: tuple[Path, ...] = ()) -> None:
    import av

    if output.exists():
        shutil.rmtree(cache, ignore_errors=True)
        return
    cache.mkdir(parents=True, exist_ok=True)
    with av.open(str(source)) as clip:
        stream = clip.streams.video[0]
        size = (stream.width, stream.height)
        # VideoRecorder publishes only after the whole stream is flushed.
        recorder = VideoRecorder(cache, size, fps)
        try:
            for index, frame in enumerate(clip.decode(stream)):
                edited = cache / f"{index}{editor.output_extension}"
                if not edited.exists():
                    photo = cache / "source.jpg"
                    frame.to_image().save(photo, quality=90)
                    editor.edit_image(photo, prompt, edited, reference_paths=list(references))
                try:
                    with Image.open(edited) as image:
                        fitted = image.convert("RGB").resize(size, Image.Resampling.LANCZOS)
                except OSError:
                    edited.unlink(missing_ok=True)
                    raise
                recorder.write(fitted, frame.time)
        except BaseException:
            recorder.close(save=False)
            raise
        recorder.close()
        recorder.path.replace(output)
    shutil.rmtree(cache, ignore_errors=True)

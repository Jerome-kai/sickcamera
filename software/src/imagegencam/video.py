"""Record timestamped camera frames to a local MP4."""
from datetime import datetime
from fractions import Fraction
from pathlib import Path

from PIL import Image

VIDEO_RATES = (24, 25, 30, 50, 60)


class VideoRecorder:
    def __init__(self, directory: Path, size: tuple[int, int], fps: int):
        try:
            import av
        except ImportError as exc:
            raise RuntimeError("Install PyAV to record video") from exc

        directory.mkdir(parents=True, exist_ok=True)
        stamp = datetime.now().strftime("%Y%m%d-%H%M%S-%f")
        self.path = directory / f"{stamp}-{fps}fps.mp4"
        self.partial = self.path.with_suffix(".mp4.part")
        self.fps = fps
        self.first_frame_at = None
        self.last_pts = -1
        self.encoded_bytes = 0
        self.container = av.open(str(self.partial), "w", format="mp4")
        try:
            self.stream = self.container.add_stream("libx264", rate=fps)
            self.stream.width, self.stream.height = (n - n % 2 for n in size)
            self.stream.pix_fmt = "yuv420p"
            self.stream.options = {"preset": "ultrafast", "tune": "zerolatency"}
            self.container.start_encoding()
        except Exception:
            self.close(save=False)
            raise

    def write(self, image: Image.Image, now: float) -> None:
        import av

        if self.first_frame_at is None:
            self.first_frame_at = now
        # Preserve elapsed time across late frames, even when the encoder or
        # sensor cannot keep up with the requested cadence.
        pts = round((now - self.first_frame_at) * self.fps)
        if pts <= self.last_pts:
            return
        frame = av.VideoFrame.from_image(image)
        frame.pts = pts
        frame.time_base = Fraction(1, self.fps)
        for packet in self.stream.encode(frame):
            size = packet.size
            self.container.mux(packet)
            self.encoded_bytes += size
        self.last_pts = pts

    def progress(self) -> str:
        seconds = max(0, self.last_pts) // self.fps
        return f"{seconds // 60:02d}:{seconds % 60:02d}  {self.encoded_bytes / 1048576:.1f} MiB"

    def close(self, *, save: bool = True) -> None:
        try:
            try:
                if save:
                    if self.last_pts < 0:
                        raise RuntimeError("No frames recorded")
                    for packet in self.stream.encode():
                        self.container.mux(packet)
            finally:
                self.container.close()
            if save:
                self.partial.replace(self.path)
        finally:
            self.partial.unlink(missing_ok=True)

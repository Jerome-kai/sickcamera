"""Collect disposable previews and abandoned AI video work files only."""
import logging
import re
import time
from pathlib import Path
from threading import Lock

logger = logging.getLogger(__name__)
_scan_lock = Lock()
_DAY = 86400
_VIDEO_JOB = re.compile(r"\d{8}-\d{6}-\d{6}-\d+fps-ai")
_FRAME = re.compile(r"(?:source\.jpg|\d+\.(?:png|webp|jpg|jpeg)|\d{8}-\d{6}-\d{6}-\d+fps\.mp4)(?:\.part)?")


def _cache_files(data: Path):
    if data.is_symlink():
        return
    thumbnails = data / "thumbnails"
    if not thumbnails.is_symlink():
        # The gallery mirrors generated/<day>/<name> in this dedicated cache.
        yield from thumbnails.glob("*.jpg")
        for day in thumbnails.glob("*"):
            if not day.is_symlink() and day.is_dir():
                yield from day.glob("*.jpg")

    queue = data / "queue"
    pending = queue / "generation"
    frames = pending / "frames"
    failed = queue / "failed"
    if any(path.is_symlink() for path in (queue, pending, frames, failed)):
        return
    for folder in frames.glob("*"):
        if folder.is_symlink() or not _VIDEO_JOB.fullmatch(folder.name) or not folder.is_dir():
            continue
        # Keep paid frames even for a failed or unreadable queue entry.
        if any((directory / (folder.name + suffix)).exists()
               for directory in (pending, failed) for suffix in (".json", ".json.tmp", ".json.corrupt")):
            continue
        for file in folder.iterdir():
            if _FRAME.fullmatch(file.name):
                yield file


def scan_cache(project_root: Path, *, clear: bool = False, automatic: bool = False) -> dict[str, int]:
    """Count eligible files, or return actual removals when clearing."""
    cutoff = time.time() - (7 if automatic else 1) * _DAY
    data = project_root / "data"
    count = size = errors = 0
    with _scan_lock:
        try:
            for file in _cache_files(data):
                try:
                    if file.is_symlink() or not file.is_file():
                        continue
                    info = file.stat()
                    if info.st_mtime >= cutoff:
                        continue
                    if clear:
                        file.unlink()
                    size += info.st_size
                    count += 1
                except FileNotFoundError:
                    continue
                except OSError:
                    errors += 1
        except OSError:
            errors += 1
            logger.exception("Could not finish scanning the camera cache")
    return {"files": count, "bytes": size, "errors": errors}

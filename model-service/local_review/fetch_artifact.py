"""Download public artifacts in resumable ranges and verify the published SHA256."""

import argparse
import concurrent.futures
import hashlib
import time
import urllib.request
from pathlib import Path


def download(url, target, size, sha256, workers=8, proxy=None):
    target = Path(target)
    target.parent.mkdir(parents=True, exist_ok=True)

    def valid_file():
        if not target.exists() or target.stat().st_size != size:
            return False
        with target.open("rb") as stream:
            return hashlib.file_digest(stream, "sha256").hexdigest() == sha256

    if valid_file():
        print(f"Already verified: {target.name}", flush=True)
        return
    chunk_size = 1024**2
    chunks = target.parent / (target.name + ".chunks-1m")
    chunks.mkdir(exist_ok=True)
    ranges = [
        (i, start, min(size - 1, start + chunk_size - 1))
        for i, start in enumerate(range(0, size, chunk_size))
    ]

    def fetch(entry):
        index, start, end = entry
        destination = chunks / f"{index:05d}.part"
        if destination.exists() and destination.stat().st_size == end - start + 1:
            return destination
        opener = urllib.request.build_opener(
            urllib.request.ProxyHandler({"https": proxy} if proxy else {})
        )
        for attempt in range(4):
            try:
                request = urllib.request.Request(url, headers={"Range": f"bytes={start}-{end}"})
                with opener.open(request, timeout=30) as response:
                    if response.status != 206:
                        raise RuntimeError(f"Range unsupported: {response.status}")
                    if response.headers.get("Content-Range") != f"bytes {start}-{end}/{size}":
                        raise RuntimeError("Unexpected Content-Range")
                    data = response.read(end - start + 2)
                if len(data) != end - start + 1:
                    raise RuntimeError("Incomplete range")
                destination.write_bytes(data)
                return destination
            except Exception:
                if attempt == 3:
                    raise
                time.sleep(attempt + 1)

    start_time = time.perf_counter()
    completed = 0
    last_print = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as executor:
        futures = [executor.submit(fetch, entry) for entry in ranges]
        for future in concurrent.futures.as_completed(futures):
            path = future.result()
            completed += path.stat().st_size
            elapsed = time.perf_counter() - start_time
            if elapsed - last_print >= 10 or completed == size:
                print(
                    f"{target.name}: {completed / size:.1%}, "
                    f"{completed / 1024**2:.0f}/{size / 1024**2:.0f} MiB, "
                    f"{completed / 1024**2 / max(elapsed, 0.01):.1f} MiB/s",
                    flush=True,
                )
                last_print = elapsed
    temporary = target.with_suffix(target.suffix + ".assembling")
    digest = hashlib.sha256()
    with temporary.open("wb") as output:
        for index, _, _ in ranges:
            data = (chunks / f"{index:05d}.part").read_bytes()
            output.write(data)
            digest.update(data)
    if digest.hexdigest() != sha256:
        raise RuntimeError(f"SHA256 mismatch: {target.name}")
    temporary.replace(target)
    # Remove only the numbered chunks created by this download; no recursive deletion.
    for index, _, _ in ranges:
        (chunks / f"{index:05d}.part").unlink()
    chunks.rmdir()
    print(f"SHA256 verified: {target}", flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--url", required=True)
    parser.add_argument("--target", type=Path, required=True)
    parser.add_argument("--size", type=int, required=True)
    parser.add_argument("--sha256", required=True)
    parser.add_argument("--workers", type=int, default=8)
    parser.add_argument("--proxy")
    args = parser.parse_args()
    download(args.url, args.target, args.size, args.sha256, args.workers, args.proxy)


if __name__ == "__main__":
    main()

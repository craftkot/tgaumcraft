#!/usr/bin/env python3
"""Verify a real client screenshot contains the logged BETA26 Crucible bubble color."""
from __future__ import annotations

import re
import sys
from collections import deque
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter


def center_pixels(image: Image.Image) -> np.ndarray:
    rgb = image.convert("RGB")
    width, height = rgb.size
    if width < 640 or height < 400:
        raise ValueError(f"screen too small for a stable center crop: {width}x{height}")
    return np.asarray(
        rgb.crop((width * 35 // 100, height * 30 // 100,
                  width * 65 // 100, height * 70 // 100)),
        dtype=np.uint8,
    )


CRUCIBLE_ROI_FRACTIONS = (0.29, 0.71, 0.23, 0.77)

ASPECT_CHROMA_TOLERANCE = 0.045
LOCAL_BACKGROUND_FILTER_SIZE = 9
MIN_ADDITIVE_DELTA = 30.0
MIN_ADDITIVE_LUMA = 10.0


def crucible_pixels(image: Image.Image) -> tuple[np.ndarray, tuple[int, int, int, int]]:
    """Crop the bowl aperture plus edge-spawned billboards from the 1024x768 fixture."""
    rgb = image.convert("RGB")
    width, height = rgb.size
    viewport_width = min(width, 1024)
    viewport_height = min(height, 768)
    if viewport_width < 1024 or viewport_height < 768:
        raise ValueError(
            f"native Crucible fixture viewport is too small: {viewport_width}x{viewport_height}"
        )
    x0 = round(viewport_width * CRUCIBLE_ROI_FRACTIONS[0])
    x1 = round(viewport_width * CRUCIBLE_ROI_FRACTIONS[1])
    y0 = round(viewport_height * CRUCIBLE_ROI_FRACTIONS[2])
    y1 = round(viewport_height * CRUCIBLE_ROI_FRACTIONS[3])
    return np.asarray(rgb.crop((x0, y0, x1, y1)), dtype=np.uint8), (
        x0, y0, viewport_width, viewport_height
    )


def metrics(pixels: np.ndarray) -> dict[str, float | int]:
    rgb = pixels.astype(np.int16)
    luminance = 0.2126 * rgb[:, :, 0] + 0.7152 * rgb[:, :, 1] + 0.0722 * rgb[:, :, 2]
    return {
        "mean_luma": float(luminance.mean()),
        "std_luma": float(luminance.std()),
        "unique_colors": int(np.unique(pixels.reshape(-1, 3), axis=0).shape[0]),
    }


def linear_to_srgb(values: np.ndarray) -> np.ndarray:
    """Convert the logged linear particle tint to an sRGB luminance estimate."""
    values = np.asarray(values, dtype=np.float32)
    return np.where(
        values <= 0.0031308,
        12.92 * values,
        1.055 * np.power(values, 1.0 / 2.4) - 0.055,
    )


def expected_output_color_mask(
    pixels: np.ndarray, expected_rgb: tuple[float, float, float]
) -> tuple[np.ndarray, float]:
    """Find additive particle pixels after removing the local animated-water background.

    Crucible bubbles use BETA26's GL_ONE blend. The final framebuffer pixel is
    the particle contribution composited over the moving fluid, so its absolute
    chroma is not the source aspect tint. A 9x9 median estimates the local fluid
    color; the positive delta is compared in sRGB chroma to the logged tint.
    """
    rgb = pixels.astype(np.int16)
    background = np.asarray(
        Image.fromarray(pixels.astype(np.uint8), mode="RGB").filter(
            ImageFilter.MedianFilter(size=LOCAL_BACKGROUND_FILTER_SIZE)
        ),
        dtype=np.int16,
    )
    delta = np.maximum(rgb - background, 0).astype(np.float32)
    total = delta.sum(axis=2)
    observed = delta / np.maximum(total[:, :, None], 1.0)

    expected_linear = np.asarray(expected_rgb, dtype=np.float32)
    expected_srgb = linear_to_srgb(expected_linear)
    expected_chroma = expected_srgb / max(float(expected_srgb.sum()), 1.0)
    error = np.max(np.abs(observed - expected_chroma[None, None, :]), axis=2)

    luminance = 0.2126 * delta[:, :, 0] + 0.7152 * delta[:, :, 1] + 0.0722 * delta[:, :, 2]
    expected_luma = float(np.dot(expected_srgb, (0.2126, 0.7152, 0.0722)) * 255.0)
    minimum_luma = max(MIN_ADDITIVE_LUMA, expected_luma * 0.10)
    return (
        (total >= MIN_ADDITIVE_DELTA)
        & (luminance >= minimum_luma)
        & (error <= ASPECT_CHROMA_TOLERANCE),
        minimum_luma,
    )

def component_sizes(mask: np.ndarray) -> list[int]:
    """Return 8-connected component sizes without SciPy/OpenCV dependencies."""
    height, width = mask.shape
    visited = np.zeros(mask.shape, dtype=bool)
    sizes: list[int] = []
    for y, x in zip(*np.where(mask)):
        if visited[y, x]:
            continue
        visited[y, x] = True
        pending = deque([(int(y), int(x))])
        size = 0
        while pending:
            cy, cx = pending.popleft()
            size += 1
            for dy in (-1, 0, 1):
                for dx in (-1, 0, 1):
                    ny, nx = cy + dy, cx + dx
                    if (
                        0 <= ny < height
                        and 0 <= nx < width
                        and mask[ny, nx]
                        and not visited[ny, nx]
                    ):
                        visited[ny, nx] = True
                        pending.append((ny, nx))
        sizes.append(size)
    return sorted(sizes, reverse=True)


def verify_images(
    before: Image.Image, after: Image.Image, expected_rgb: tuple[float, float, float]
) -> dict[str, float | int | str]:
    if before.size != after.size:
        raise ValueError(f"before/after dimensions differ: {before.size} vs {after.size}")
    if len(expected_rgb) != 3 or any(
        not np.isfinite(c) or c <= 0.0 or c > 1.0 for c in expected_rgb
    ):
        raise ValueError(f"invalid expected bubble RGB: {expected_rgb}")

    before_scene = center_pixels(before)
    after_scene = center_pixels(after)
    before_stats = metrics(before_scene)
    after_stats = metrics(after_scene)
    for label, stats in (("before", before_stats), ("after", after_stats)):
        if stats["mean_luma"] < 18.0 or stats["std_luma"] < 6.0 or stats["unique_colors"] < 20:
            raise ValueError(
                f"{label} center view is not a visible lit scene: "
                f"mean_luma={stats['mean_luma']:.2f} std_luma={stats['std_luma']:.2f} "
                f"unique_colors={stats['unique_colors']}"
            )

    before_bowl, bounds = crucible_pixels(before)
    after_bowl, after_bounds = crucible_pixels(after)
    if bounds != after_bounds:
        raise ValueError(f"Crucible ROI geometry differs: {bounds} vs {after_bounds}")

    before_mask, minimum_luma = expected_output_color_mask(before_bowl, expected_rgb)
    after_mask, _ = expected_output_color_mask(after_bowl, expected_rgb)
    # A matching bright pixel that was already present in the water-only
    # baseline is not evidence of a newly rendered aspect particle.
    bubble_mask = after_mask & ~before_mask

    x0, y0, viewport_width, viewport_height = bounds
    yy, xx = np.mgrid[0:bubble_mask.shape[0], 0:bubble_mask.shape[1]]
    absolute_x = xx + x0
    absolute_y = yy + y0
    crosshair = (
        (absolute_x - viewport_width / 2) ** 2
        + (absolute_y - viewport_height / 2) ** 2
        <= 8 ** 2
    )
    bubble_mask &= ~crosshair
    components = component_sizes(bubble_mask)
    visible_components = [size for size in components if size >= 2]
    bubble_pixel_count = int(bubble_mask.sum())
    if bubble_pixel_count < 4 or not visible_components:
        raise ValueError(
            "no new bright Crucible bubble cluster matching the logged aspect chroma: "
            f"new_tinted_pixels={bubble_pixel_count} "
            f"components_ge_2px={len(visible_components)} "
            f"largest_components={visible_components[:5]} "
            f"minimum_luma={minimum_luma:.1f} expected_rgb={expected_rgb}"
        )

    return {
        "before_luma": round(float(before_stats["mean_luma"]), 2),
        "after_luma": round(float(after_stats["mean_luma"]), 2),
        "before_unique": int(before_stats["unique_colors"]),
        "after_unique": int(after_stats["unique_colors"]),
        "new_bubble_pixels": bubble_pixel_count,
        "new_bubble_components": len(visible_components),
        "largest_bubble_components": ",".join(map(str, visible_components[:5])),
        "minimum_luma": round(minimum_luma, 1),
        "expected_rgb": ",".join(f"{c:.4f}" for c in expected_rgb),
    }


def is_usable_burst_frame(path: Path) -> bool:
    """Reject the command-overlay first frame and non-native thumbnail captures."""
    name = path.name
    return not name.endswith("-thumb.png") and not name.endswith("-after-00.png")


def verify_burst(
    before: Image.Image,
    candidates: list[tuple[str, Image.Image]],
    expected_rgb: tuple[float, float, float],
) -> tuple[str, dict[str, float | int | str]]:
    """Accept the first real frame that contains the logged aspect-colored particle."""
    failures: list[str] = []
    for label, after in candidates:
        if not is_usable_burst_frame(Path(label)):
            failures.append(f"{label}: ignored command-overlay/thumbnail frame")
            continue
        try:
            return label, verify_images(before, after, expected_rgb)
        except ValueError as error:
            failures.append(f"{label}: {error}")
    if not candidates:
        raise ValueError("no Crucible bubble screenshots were supplied")
    raise ValueError("no captured frame contains a visible Crucible bubble; " + " | ".join(failures))


def expected_rgb_from_log(path: Path) -> tuple[float, float, float]:
    log = path.read_text(encoding="utf-8", errors="replace")
    if "TC_SMOKE_CRUCIBLE_BUBBLE_SPAWN=YES" not in log:
        raise ValueError("client log has no actual Crucible bubble spawn marker")
    if "TC_SMOKE_CRUCIBLE_BUBBLE_RENDERED=YES" not in log:
        raise ValueError("client log has no actual Crucible bubble render marker")
    match = re.search(
        r"TC_SMOKE_CRUCIBLE_BUBBLE_CREATED=YES id=\d+ .*?rgb=([0-9.]+),([0-9.]+),([0-9.]+)",
        log,
    )
    if not match:
        raise ValueError("client log has no actual TC_SMOKE_CRUCIBLE_BUBBLE_CREATED RGB marker")
    return tuple(float(match.group(i)) for i in range(1, 4))


def self_test() -> None:
    expected = (0.7098039216, 0.7098039216, 0.8039215686)
    yy, xx = np.mgrid[0:800, 0:1280]
    pixels = np.empty((800, 1280, 3), dtype=np.uint8)
    pixels[:, :, 0] = 28 + (xx % 83)
    pixels[:, :, 1] = 34 + (yy % 79)
    pixels[:, :, 2] = 38 + ((xx + yy) % 91)
    before = Image.fromarray(pixels, mode="RGB")
    ImageDraw.Draw(before).rectangle((471, 315, 562, 399), fill=(190, 190, 190))

    # This reproduces GL_ONE output with the blue framebuffer channel clipped.
    # The local median must recover the grey water behind the saturated sprite.
    after = before.copy()
    ImageDraw.Draw(after).ellipse((498, 336, 506, 344), fill=(254, 254, 255))
    result = verify_images(before, after, expected)
    if result["new_bubble_pixels"] < 4 or result["new_bubble_components"] < 1:
        raise AssertionError(f"saturated additive bubble was not detected: {result}")

    # BETA26 samples bubble positions across 5..26 / 32 of each block axis.
    # A real edge spawn can sit beyond the former narrow center crop while
    # remaining inside the Crucible aperture and its billboard footprint.
    edge_before = before.copy()
    ImageDraw.Draw(edge_before).rectangle((700, 430, 740, 475), fill=(190, 190, 190))
    edge_after = edge_before.copy()
    ImageDraw.Draw(edge_after).ellipse((714, 442, 724, 463), outline=(254, 254, 255), width=2)
    edge_result = verify_images(edge_before, edge_after, expected)
    if edge_result["new_bubble_pixels"] < 4 or edge_result["new_bubble_components"] < 1:
        raise AssertionError(f"edge-of-aperture bubble was not detected: {edge_result}")

    overlay = before.copy()
    ImageDraw.Draw(overlay).rectangle((300, 600, 700, 700), fill=(255, 255, 255))
    selected, burst_result = verify_burst(
        before,
        [
            ("10-crucible-bubble-after-00.png", overlay),
            ("10-crucible-bubble-after-01.png", after.copy()),
            ("10-crucible-bubble-after-02.png", after.copy()),
        ],
        expected,
    )
    if selected != "10-crucible-bubble-after-01.png" or burst_result["new_bubble_pixels"] < 4:
        raise AssertionError(f"burst verifier did not select the first visible frame: {selected} {burst_result}")

    for label, candidate in (
        ("identical", before.copy()),
        ("outside ROI", before.copy()),
    ):
        if label == "outside ROI":
            ImageDraw.Draw(candidate).ellipse((800, 300, 820, 320), fill=(223, 235, 255))
        try:
            verify_images(before, candidate, expected)
        except ValueError:
            pass
        else:
            raise AssertionError(f"{label} screenshot must fail closed")

    single = before.copy()
    ImageDraw.Draw(single).point((500, 340), fill=(223, 235, 255))
    try:
        verify_images(before, single, expected)
    except ValueError:
        pass
    else:
        raise AssertionError("one pixel must not pass as a bubble")

    # BETA26 surface froth tint is (0.5, 0.5, 0.7), not the aspect bubble tint.
    froth_before = before.copy()
    ImageDraw.Draw(froth_before).rectangle((471, 315, 562, 399), fill=(150, 150, 150))
    froth = froth_before.copy()
    ImageDraw.Draw(froth).ellipse((498, 336, 506, 344), outline=(200, 200, 220), width=2)
    try:
        verify_images(froth_before, froth, expected)
    except ValueError:
        pass
    else:
        raise AssertionError("surface froth tint must not pass as an aspect-colored bubble")

    # Captured NeoForge frames show the bubble over the changed green water surface.
    # These approximate measured pixels (water 70/125/120, bubble 134/178/189)
    # ensure the local-background model accepts real in-world compositing.
    water_before = Image.fromarray(pixels.copy(), mode="RGB")
    ImageDraw.Draw(water_before).rectangle((300, 180, 720, 590), fill=(70, 125, 120))
    water_after = water_before.copy()
    ImageDraw.Draw(water_after).ellipse((650, 520, 675, 545), outline=(134, 178, 189), width=3)
    water_result = verify_images(water_before, water_after, expected)
    if water_result["new_bubble_pixels"] < 4 or water_result["new_bubble_components"] < 1:
        raise AssertionError(f"water-composited bubble was not detected: {water_result}")

    if is_usable_burst_frame(Path("10-crucible-bubble-after-00.png")):
        raise AssertionError("command-overlay frame 00 must not be used as bubble evidence")
    if not is_usable_burst_frame(Path("10-crucible-bubble-after-01.png")):
        raise AssertionError("first clean native frame must remain eligible")
    if is_usable_burst_frame(Path("10-crucible-bubble-after-thumb.png")):
        raise AssertionError("thumbnail must not be used as native-resolution evidence")

    # A pre-existing bright aspect-colored patch in the water-only baseline
    # must not be accepted again if the after image is unchanged.
    static_before = before.copy()
    ImageDraw.Draw(static_before).ellipse((498, 336, 506, 344), fill=(223, 235, 255))
    try:
        verify_images(static_before, static_before.copy(), expected)
    except ValueError:
        pass
    else:
        raise AssertionError("a static baseline highlight must not pass as a new bubble")

    dark = Image.new("RGB", before.size, (8, 8, 8))
    try:
        verify_images(dark, dark.copy(), expected)
    except ValueError:
        pass
    else:
        raise AssertionError("dark/black screenshots must fail the lit-scene gate")

    print(
        "Crucible bubble screenshot verifier self-test: PASS "
        "(local median background, saturated GL_ONE output, sRGB additive tint, "
        "water-composited bubble, first-hit burst selection, ROI/edge spawn, "
        "outside-ROI rejection, overlay/thumbnail exclusion, baseline subtraction, "
        "single-pixel, froth-color, "
        "static-highlight and dark-scene rejection)"
    )


def main(argv: list[str]) -> int:
    if argv == ["--self-test"]:
        self_test()
        return 0
    if len(argv) < 3:
        print(
            "usage: verify_crucible_bubble_screenshots.py BEFORE.png AFTER1.png [AFTER2.png ...] CLIENT.LOG | --self-test",
            file=sys.stderr,
        )
        return 2
    before_path = Path(argv[0])
    after_paths = [
        Path(value) for value in argv[1:-1]
        if is_usable_burst_frame(Path(value))
    ]
    log_path = Path(argv[-1])
    expected = expected_rgb_from_log(log_path)
    failures: list[str] = []
    selected_path: Path | None = None
    result: dict[str, float | int | str] | None = None
    with Image.open(before_path) as before:
        for after_path in after_paths:
            try:
                with Image.open(after_path) as after:
                    candidate_result = verify_images(before, after, expected)
            except ValueError as error:
                failures.append(f"{after_path.name}: {error}")
                continue
            selected_path = after_path
            result = candidate_result
            break
    if result is None or selected_path is None:
        raise ValueError("no captured frame contains a visible Crucible bubble; " + " | ".join(failures))
    print(
        "CRUCIBLE_BUBBLE_SCREENSHOTS=PASS "
        f"selected_frame={selected_path.name} "
        f"before_luma={result['before_luma']} after_luma={result['after_luma']} "
        f"before_unique={result['before_unique']} after_unique={result['after_unique']} "
        f"new_bubble_pixels={result['new_bubble_pixels']} "
        f"new_bubble_components={result['new_bubble_components']} "
        f"largest_bubble_components={result['largest_bubble_components']} "
        f"minimum_luma={result['minimum_luma']} expected_rgb={result['expected_rgb']}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))

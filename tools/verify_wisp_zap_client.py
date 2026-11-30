#!/usr/bin/env python3
"""Fail-closed verifier for a real two-entity BETA26 Wisp zap client smoke."""
from pathlib import Path
import argparse
import bisect
import json
import math
import re
import shutil
import statistics
import subprocess
import sys
import tempfile
from fractions import Fraction
from collections import deque


SCREENSHOTS = (
    "78-wisp-aim-check.png",
    "79-wisp-before-a.png",
    "79-wisp-before-b.png",
    "79-wisp-third-person-before-zap.png",
    "80-wisp-zap-frame-a.png",
    "81-wisp-zap-frame-b.png",
    "82-wisp-zap-frame-c.png",
    "83-wisp-zap-after-expiry.png",
)

AIM_SCREENSHOTS = SCREENSHOTS[:1]
BASELINE_SCREENSHOTS = SCREENSHOTS[1:3]
BOLT_BASELINE_SCREENSHOT = "79-wisp-third-person-before-zap.png"
AIM_ROI = (128, 128, 448, 320)
# The smoke viewport is 1024x768 at the left of the 1280x800 X11 root.
# The 85-degree broadside view keeps both Wisp and player endpoints inside one additive-delta ROI.
BOLT_ROI = (768, 480, 128, 280)  # width, height, left, top
# The real-client fixture locks the third-person camera and uses a 2.236-block
# broadside beam. Inspect only its central 180x90px span: this excludes the
# moving Wisp billboard and player model while retaining >170px of the actual
# additive FXBolt. The broad ROI remains available to general detector tests.
BOLT_CAPTURE_ROI = (180, 90, 230, 500)  # width, height, left, top
# The 2.236-block broadside smoke beam measures >239px after endpoint-glow trimming.
# A 40px cutoff also accepted the moving Wisp billboard residual (51.9px), not a bolt.
MIN_BOLT_PROJECTED_LENGTH = 80.0
# RenderLevelStageEvent timestamps the draw submission, while X11 records the
# later presented framebuffer. A bounded four-refresh window covers the
# measured 2–3 frame swapchain latency without accepting frames after expiry.
MAX_BOLT_PRESENTATION_LAG_FRAMES = 4
VIEWPORT_WIDTH = 1024
VIEWPORT_HEIGHT = 768


def expected_side_view_pitch(beam_pitch: float) -> float:
    """Center the camera vertically between the player and the live Wisp."""
    return max(-45.0, min(45.0, beam_pitch * 0.5))


def side_view_beam_separation(beam_yaw: float, beam_pitch: float, camera_yaw: float, camera_pitch: float) -> float:
    """Angle between the beam axis and camera view; reject near-axis captures."""
    yaw_delta = math.radians((camera_yaw - beam_yaw + 180.0) % 360.0 - 180.0)
    beam_pitch_rad = math.radians(beam_pitch)
    camera_pitch_rad = math.radians(camera_pitch)
    view_dot = (
        math.cos(beam_pitch_rad) * math.cos(camera_pitch_rad) * math.cos(yaw_delta)
        + math.sin(beam_pitch_rad) * math.sin(camera_pitch_rad)
    )
    return math.degrees(math.acos(max(-1.0, min(1.0, view_dot))))

REQUIRED_LOG_MARKERS = (
    "TC_SMOKE_WISP_CHUNK_LOADED=YES",
    "TC_SMOKE_WISP_STAGING_FROZEN=YES",
    "TC_SMOKE_WISP_PLAYER_SUPPORT_PREBUILT=YES",
    "TC_SMOKE_WISP_STAGING_RELEASED=YES",
    "TC_SMOKE_WISP_RENDERED=YES",
    "TC_SMOKE_WISP_FRAME_COMPLETE=YES",
    "TC_SMOKE_WISP_ATTACK_INPUT=YES",
    "TC_SMOKE_WISP_CLIENT_ATTACK=YES",
    "TC_SMOKE_WISP_CAMERA_TRACK=YES",
    "TC_SMOKE_WISP_CAMERA_TRACKING_STOPPED=YES",
    "TC_SMOKE_WISP_CAMERA_SIDE_VIEW=YES",
    "TC_SMOKE_WISP_SIDE_VIEW_RENDERED=YES",
    "TC_SMOKE_WISP_CAMERA_TRACK_PRE_ATTACK=YES",
    "TC_SMOKE_WISP_HURT=YES accepted=true",
    "TC_SMOKE_WISP_TARGET_SET=YES",
    "TC_SMOKE_WISP_SUPPORT_BLOCK=YES",
    "TC_SMOKE_WISP_NAMED_SOURCE=YES",
    "TC_SMOKE_WISP_SOURCE_BASE_CLEAR=YES",
    "TC_SMOKE_WISP_ZAP_FRAME=YES",
    "TC_SMOKE_WISP_ZAP_EXPIRED=YES",
)

REQUIRED_STATUS = (
    "WISP_FIXTURE_PLATFORM_FILL=YES",
    "WISP_ZAP_ATTACK_INPUT=REAL_CLIENT_LEFT_CLICK",
    "WISP_FIXTURE_TELEPORT=YES",
    "WISP_CAMERA_SUPPORT_PREBUILT=YES relativeTo=LIVE_WISP_XZ fixedY=144..147 block=minecraft:obsidian radius=1",
    "WISP_CAMERA_SUPPORT_PLATFORM=YES checked=live_wisp_fill blocks=36",
    "WISP_CAMERA_PLAYER_SUPPORT_PREBUILT=YES relativeTo=LIVE_WISP_XZ_AND_Y offset=+1,-1,+2 block=minecraft:barrier",
    "WISP_SIGHTLINE_FILL_RESULT=YES",
    "WISP_CAMERA_SIGHTLINE_CLEAR=YES originalFloor=6,148,6..14,148,14",
    "WISP_CAMERA_SIGHTLINE_BLOCK_CLEAR=YES block=11,148,9",
    "WISP_CAMERA_LIVE_SUPPORT_HEIGHT=YES blockBelow=barrier blockTwoBelow=air",
    "WISP_CAMERA_LIVE_SUPPORT=YES checked=player_block_below block=minecraft:barrier",
    "WISP_CAMERA_STAGING_FREEZE=YES",
    "WISP_CAMERA_STAGING_RELEASE=YES",
    "WISP_SERVER_OR_CLIENT_MARKER_CONFIRMED=Set own game mode to Survival Mode line=",
    "TC_SMOKE_WISP_PLAYER_SURVIVAL=YES",
    "WISP_ATTACK_CLICK_DISPATCHED=YES",
    "WISP_ZAP_AIM=PREAIMED_SPAWN",
    "WISP_CAMERA_TELEMETRY=PASS",
    "WISP_CAMERA_KNOCKBACK_RESISTANCE=100_PERCENT_HORIZONTAL",
    "WISP_CAMERA_CAPTURE_TELEMETRY=PASS",
    "WISP_RENDER_AFTER_PREAIMED_SPAWN=YES",
    "WISP_RENDER_PREATTACK_TRACKING=YES",
    "WISP_RENDER_FRAME_COMPLETE=YES",
    "WISP_RENDER_FIRST_FRAME=YES",
    "WISP_RENDER_FIRST_FRAME_ID=",
    "WISP_RENDER_FIRST_FRAME_TICK=",
    "WISP_RENDER_FIRST_FRAME_LINE_NUMBER=",
    "WISP_RENDER_FIRST_FRAME_CAMERA_SAMPLE=",
    "WISP_RENDER_CAPTURE_ID=",
    "WISP_RENDER_CAPTURE_TICK=",
    "WISP_RENDER_CAPTURE_FOR_ATTACK_INPUT=YES",
    "WISP_RENDER_CAPTURE_SOURCE=ATTACK_INPUT_FRAME",
    "WISP_RENDER_CAPTURE_METHOD=VIDEO_PRE_ATTACK_FRAME",
    "WISP_ATTACK_INPUT_FRAME_MONOTONIC_NS=",
    "WISP_ATTACK_INPUT_FRAME_HIT_DISTANCE=",
    "WISP_ATTACK_INPUT_FRAME_VIDEO_OFFSET=",
    "WISP_RENDER_CAPTURE_VALIDATED_AFTER_HIT=YES",
    "WISP_ATTACK_TARGET_CONFIRMED=YES",
    "WISP_ATTACKABLE_FRAME=YES",
    "WISP_ATTACK_INPUT_FRAME=YES",
    "WISP_ATTACK_INPUT_FRAME_CORRELATION=PASS source=InputEvent+AttackEntityEvent",
    "WISP_ATTACK_CAMERA_REAIM=",
    "WISP_ATTACK_CAMERA_FRAME=YES",
    "WISP_ATTACK_CAMERA_FRAME_COMPLETE=YES",
    "WISP_ATTACK_CAMERA_FRAME_USED=YES",
    "WISP_ATTACK_HURT_ACCEPTED=YES",
    "WISP_ATTACK_TARGET_SET=YES",
    "WISP_ZAP_BASELINE_CAPTURE=BEFORE_WISP_SPAWN",
    "WISP_ZAP_TEST_TIME=MIDNIGHT",
    "WISP_CAMERA_SIDE_VIEW=YES id=",
    "WISP_CAMERA_SIDE_VIEW_RENDERED=YES id=",
    "WISP_ZAP_PAYLOAD_RECEIVED=YES source=",
    "WISP_ZAP_BASELINE_CAPTURE=THIRD_PERSON_BACK_SIDE_ON_BEFORE_PAYLOAD",
    "WISP_ZAP_BASELINE_FRAME_FROM_VIDEO=YES",
    "WISP_ZAP_CAMERA_PERSPECTIVE_RESTORED=FIRST_PERSON",
    "WISP_ZAP_FRAME_OBSERVED=YES",
    "WISP_ZAP_VIDEO_STARTED=YES",
    "WISP_ZAP_VIDEO_CLOCK_END_OFFSET_NS=",
    "WISP_ZAP_VIDEO_FIRST_FRAME_MONOTONIC_NS=",
    "WISP_ZAP_VIDEO_STOPPED=YES",
    "WISP_ZAP_FRAME_CAPTURE=YES",
    "WISP_ZAP_VIDEO_FRAME_INDEX=YES",
    "WISP_ZAP_VIDEO_FRAMES_EXTRACTED=YES",
    "WISP_ZAP_EFFECT_EXPIRED=YES",
    "WISP_AIM_SCREENSHOT_VISIBLE=YES",
    "WISP_ESSENTIA_TEXTURE_NO_LOAD_ERRORS=PASS",
    "WISP_ALL_WISP_TEXTURES_NO_LOAD_ERRORS=PASS",
    "WISP_ZAP_REAL_CLIENT=PASS",
)

BAD_LOG_PATTERNS = (
    re.compile(
        r"(?:Missing textures|Unable to load texture|Failed to load texture).*(?:essentia|auranodes|particles)\.png"
        r"|(?:essentia|auranodes|particles)\.png.*(?:missing texture|Unable to load)",
        re.IGNORECASE,
    ),
    re.compile(r'Exception in thread "Render thread"|Minecraft has crashed|Mod loading has failed', re.IGNORECASE),
)




def _is_crosshair_pixel(x: int, y: int, width: int, height: int) -> bool:
    """Identify the fixed 2px-thick vanilla crosshair drawn over the scene."""
    center_x = width // 2 - 1
    center_y = height // 2 - 1
    vertical = center_x - 1 <= x <= center_x and center_y - 9 <= y <= center_y + 8
    horizontal = center_y - 1 <= y <= center_y and center_x - 9 <= x <= center_x + 8
    return vertical or horizontal


def _read_aer_pixels(path: Path) -> tuple[list[str], list[int], list[int]]:
    """Read Aer-tinted scene pixels, excluding the HUD crosshair overlay."""
    if not path.is_file() or path.stat().st_size < 128:
        return [f"missing or empty aim screenshot: {path.name}"], [], []

    width, height, left, top = AIM_ROI
    try:
        result = subprocess.run(
            [
                "convert", str(path), "-crop", f"{width}x{height}+{left}+{top}",
                "+repage", "-depth", "8", "RGB:-",
            ],
            capture_output=True,
            check=False,
        )
    except FileNotFoundError:
        return ["ImageMagick convert is required to inspect Wisp screenshots"], [], []

    if result.returncode != 0:
        detail = result.stderr.decode("utf-8", errors="replace").strip()
        return [f"cannot decode Wisp screenshot {path.name}: {detail}"], [], []

    pixels = result.stdout
    expected = width * height * 3
    if len(pixels) != expected:
        return [f"unexpected Wisp ROI byte count: {len(pixels)} != {expected}"], [], []

    xs: list[int] = []
    ys: list[int] = []
    for index in range(width * height):
        x = index % width
        y = index // width
        if _is_crosshair_pixel(x, y, width, height):
            continue
        red, green, blue = pixels[index * 3:index * 3 + 3]
        # Aer is #FFFF7E. Permit normal alpha blending against sky/stone;
        # the warm-tinted vanilla crosshair is masked separately above.
        if red >= 160 and green >= 160 and blue <= 240 and (
            red - blue >= 12 or green - blue >= 18
        ):
            xs.append(x)
            ys.append(y)
    return [], xs, ys


def _pixel_bounds(xs: list[int], ys: list[int]) -> tuple[int, int, int, int] | None:
    return (min(xs), min(ys), max(xs), max(ys)) if xs else None


def verify_aim_screenshot(path: Path) -> tuple[list[str], int, tuple[int, int, int, int] | None]:
    """Require visible Wisp pixels in the central attack-frame ROI.

    Exact aim is established independently by the same-ID EntityHitResult,
    completed camera frame, aim-dot telemetry and accepted server damage. The
    billboard centroid is not a hitbox: its screen projection can sit well below
    the crosshair even when the client actually selected and hit that entity.
    """
    errors, xs, ys = _read_aer_pixels(path)
    if errors:
        return errors, 0, None

    count = len(xs)
    bbox = _pixel_bounds(xs, ys)
    if count < 12:
        errors.append(
            f"{path.name} attack-frame ROI contains only {count} Aer-tinted pixels; expected at least 12"
        )
    return errors, count, bbox


def verify_baseline_screenshot(path: Path) -> tuple[list[str], int, tuple[int, int, int, int] | None]:
    """Require a clean crosshair ROI before the Wisp is summoned."""
    errors, xs, ys = _read_aer_pixels(path)
    if errors:
        return errors, 0, None
    bbox = _pixel_bounds(xs, ys)
    if xs:
        errors.append(
            f"{path.name} baseline already contains {len(xs)} Aer-tinted pixels; "
            "capture must happen before Wisp spawn"
        )
    return errors, len(xs), bbox


def _trim_bolt_endpoint_glow(
    points: list[tuple[int, int, float]]
) -> list[tuple[int, int, float]]:
    """Exclude a bulbous Wisp source glow while retaining the thin FXBolt body.

    The real BETA26 source billboard and its additive bolt can touch in the
    framebuffer. Treat only the locally wide endpoint as glow; do not lower
    Aer color thresholds or the global segment-size/shape requirements.
    """
    if len(points) < 64:
        return points

    count = len(points)
    mean_x = sum(point[0] for point in points) / count
    mean_y = sum(point[1] for point in points) / count
    variance_x = sum((point[0] - mean_x) ** 2 for point in points) / count
    variance_y = sum((point[1] - mean_y) ** 2 for point in points) / count
    covariance = sum(
        (point[0] - mean_x) * (point[1] - mean_y) for point in points
    ) / count
    discriminant = math.sqrt(
        max(0.0, (variance_x - variance_y) ** 2 + 4.0 * covariance ** 2)
    )
    minor_eigenvalue = max(
        0.0, (variance_x + variance_y - discriminant) / 2.0
    )
    if math.sqrt(12.0 * minor_eigenvalue) <= 28.0:
        return points

    angle = 0.5 * math.atan2(2.0 * covariance, variance_x - variance_y)
    axis_x, axis_y = math.cos(angle), math.sin(angle)
    normal_x, normal_y = -axis_y, axis_x
    projected = [
        (
            (x - mean_x) * axis_x + (y - mean_y) * axis_y,
            (x - mean_x) * normal_x + (y - mean_y) * normal_y,
        )
        for x, y, _ in points
    ]
    first_projection = min(along for along, _ in projected)
    bin_size = 8.0
    point_bins: list[int] = []
    normal_by_bin: dict[int, list[float]] = {}
    for along, across in projected:
        bin_index = int(math.floor((along - first_projection) / bin_size))
        point_bins.append(bin_index)
        normal_by_bin.setdefault(bin_index, []).append(across)

    bin_widths: list[float] = []
    for bin_index in range(max(point_bins) + 1):
        values = sorted(normal_by_bin.get(bin_index, ()))
        if len(values) < 4:
            bin_widths.append(float("inf"))
            continue
        lower = values[int((len(values) - 1) * 0.05)]
        upper = values[int(math.ceil((len(values) - 1) * 0.95))]
        bin_widths.append(upper - lower)

    best_start = best_end = run_start = -1
    for bin_index, locally_narrow in enumerate(
        [width <= 28.0 for width in bin_widths] + [False]
    ):
        if locally_narrow and run_start < 0:
            run_start = bin_index
        elif not locally_narrow and run_start >= 0:
            if bin_index - run_start > best_end - best_start:
                best_start, best_end = run_start, bin_index
            run_start = -1

    if best_start < 0 or (best_end - best_start) * bin_size < 40.0:
        return points
    core = [
        point for point, bin_index in zip(points, point_bins)
        if best_start <= bin_index < best_end
    ]
    return core if len(core) >= 64 else points


def _bolt_segment_candidates(
    path: Path, baseline_path: Path, expected_visible: bool,
    roi: tuple[int, int, int, int] | None = None,
) -> tuple[list[str], list[dict[str, float]]]:
    """Find an Aer-yellow bolt from its additive delta against a same-camera no-zap frame."""
    for candidate_path in (path, baseline_path):
        if not candidate_path.is_file() or candidate_path.stat().st_size < 128:
            return [f"missing or empty FXBolt image: {candidate_path.name}"], []

    roi_width, roi_height, roi_left, roi_top = roi or BOLT_ROI
    pixel_count = roi_width * roi_height
    expected_bytes = pixel_count * 3

    def read_roi(candidate_path: Path) -> tuple[list[str], bytes | None]:
        try:
            result = subprocess.run(
                [
                    "convert", str(candidate_path),
                    "-crop", f"{roi_width}x{roi_height}+{roi_left}+{roi_top}",
                    "+repage", "-depth", "8", "RGB:-",
                ],
                capture_output=True,
                check=False,
            )
        except FileNotFoundError:
            return ["ImageMagick convert is required to inspect FXBolt frames"], None
        if result.returncode != 0:
            detail = result.stderr.decode("utf-8", errors="replace").strip()
            return [f"cannot decode FXBolt image {candidate_path.name}: {detail}"], None
        if len(result.stdout) != expected_bytes:
            return [
                f"unexpected FXBolt ROI byte count for {candidate_path.name}: "
                f"{len(result.stdout)} != {expected_bytes}"
            ], None
        return [], result.stdout

    frame_errors, frame_pixels = read_roi(path)
    baseline_errors, baseline_pixels = read_roi(baseline_path)
    if frame_errors or baseline_errors:
        return frame_errors + baseline_errors, []
    assert frame_pixels is not None and baseline_pixels is not None

    # The Wisp can move several blocks between the melee hit and the delayed
    # 20-tick zap. Do not anchor the bolt to its stale pre-payload billboard
    # position; compare against the latest same-camera frame and detect the
    # elongated additive Aer component itself.
    mask = bytearray(pixel_count)
    for index in range(pixel_count):
        offset = index * 3
        frame_r, frame_g, frame_b = frame_pixels[offset], frame_pixels[offset + 1], frame_pixels[offset + 2]
        base_r, base_g, base_b = baseline_pixels[offset], baseline_pixels[offset + 1], baseline_pixels[offset + 2]
        delta_r = frame_r - base_r
        delta_g = frame_g - base_g
        delta_b = frame_b - base_b

        # The mask is thresholded, so its median is biased upward as dimmer
        # edge pixels fall out of the component. Use integrated Aer signal per
        # projected length instead: it includes visible component area and
        # normalizes for the beam's changing projection. Keep the 20% step
        # margin against BETA26's 2/3 -> 1/3 -> 0.1 alpha sequence.
        if (
            delta_r >= 8
            and delta_g >= 8
            and delta_b >= 0
            and delta_r - delta_b >= 4
            and delta_g - delta_b >= 4
            and delta_r >= delta_b * 1.25
            and delta_g >= delta_b * 1.25
            and abs(delta_r - delta_g) <= max(8, int(max(delta_r, delta_g) * 0.35))
        ):
            mask[index] = 1

    visited = bytearray(pixel_count)
    candidates: list[dict[str, float]] = []
    for first in range(pixel_count):
        if not mask[first] or visited[first]:
            continue
        queue = deque([first])
        visited[first] = 1
        component_points: list[tuple[int, int, float]] = []
        while queue:
            current = queue.popleft()
            x = current % roi_width
            y = current // roi_width
            offset = current * 3
            aer_delta = (
                (frame_pixels[offset] - baseline_pixels[offset])
                + (frame_pixels[offset + 1] - baseline_pixels[offset + 1])
            ) / 2.0
            component_points.append((x, y, aer_delta))
            for neighbour_y in range(max(0, y - 1), min(roi_height, y + 2)):
                row = neighbour_y * roi_width
                for neighbour_x in range(max(0, x - 1), min(roi_width, x + 2)):
                    neighbour = row + neighbour_x
                    if mask[neighbour] and not visited[neighbour]:
                        visited[neighbour] = 1
                        queue.append(neighbour)

        if len(component_points) < 64:
            continue
        component_points = _trim_bolt_endpoint_glow(component_points)
        count = len(component_points)
        if count < 64:
            continue
        sum_x = sum(point[0] for point in component_points)
        sum_y = sum(point[1] for point in component_points)
        sum_xx = sum(point[0] * point[0] for point in component_points)
        sum_yy = sum(point[1] * point[1] for point in component_points)
        sum_xy = sum(point[0] * point[1] for point in component_points)
        sum_aer_delta = sum(point[2] for point in component_points)
        aer_deltas = [point[2] for point in component_points]
        min_x = min(point[0] for point in component_points)
        min_y = min(point[1] for point in component_points)
        max_x = max(point[0] for point in component_points)
        max_y = max(point[1] for point in component_points)
        mean_x = sum_x / count
        mean_y = sum_y / count

        variance_x = max(0.0, sum_xx / count - mean_x * mean_x)
        variance_y = max(0.0, sum_yy / count - mean_y * mean_y)
        covariance = sum_xy / count - mean_x * mean_y
        discriminant = math.sqrt(
            max(0.0, (variance_x - variance_y) ** 2 + 4.0 * covariance ** 2)
        )
        major_eigenvalue = (variance_x + variance_y + discriminant) / 2.0
        minor_eigenvalue = max(
            0.0, (variance_x + variance_y - discriminant) / 2.0
        )
        major_length = math.sqrt(max(0.0, 12.0 * major_eigenvalue))
        minor_width = math.sqrt(max(0.0, 12.0 * minor_eigenvalue))
        elongation = major_eigenvalue / max(minor_eigenvalue, 0.5)
        angle = 0.5 * math.atan2(2.0 * covariance, variance_x - variance_y)
        angle_degrees = math.degrees(angle)

        # Reject compact billboards, short stars and out-of-ROI HUD/text changes.
        # The smoke camera is broadside to the beam, so a valid BETA26 FXBolt can
        # project nearly horizontally. Same-camera additive delta, component
        # size/elongation and the effect ROI distinguish it from static UI.
        if (
            major_length >= MIN_BOLT_PROJECTED_LENGTH
            and minor_width <= 28.0
            and elongation >= 8.0
            and abs(angle_degrees) <= 78.0
        ):
            candidates.append(
                {
                    "pixels": float(count),
                    "mean_aer_delta": sum_aer_delta / count,
                    "median_aer_delta": statistics.median(aer_deltas),
                    "integrated_aer_signal_per_length": sum_aer_delta / major_length,
                    "length": major_length,
                    "width": minor_width,
                    "elongation": elongation,
                    "angle_degrees": angle_degrees,
                    "left": float(min_x + roi_left),
                    "top": float(min_y + roi_top),
                    "right": float(max_x + roi_left),
                    "bottom": float(max_y + roi_top),
                }
            )

    return [], candidates


def verify_bolt_segment(
    path: Path, expected_visible: bool, baseline_path: Path,
    roi: tuple[int, int, int, int] | None = None,
) -> tuple[list[str], dict[str, float] | None]:
    errors, candidates = _bolt_segment_candidates(path, baseline_path, expected_visible, roi)
    if errors:
        return errors, None
    if expected_visible and not candidates:
        return [
            f"{path.name} has no elongated Aer-yellow FXBolt segment in the effect ROI"
        ], None
    if not expected_visible and candidates:
        candidate = max(candidates, key=lambda item: item["length"])
        return [
            f"{path.name} still contains a bolt-like segment after expiry: "
            f"pixels={candidate['pixels']:.0f} length={candidate['length']:.1f}"
        ], candidate
    if not candidates:
        return [], None
    return [], max(candidates, key=lambda item: item["length"])


def verify_bolt_cycle(
    frames: tuple[tuple[int, Path], ...], expiry_path: Path, baseline_path: Path,
    roi: tuple[int, int, int, int] | None = None,
) -> tuple[list[str], list[tuple[int, dict[str, float]]], dict[str, float] | None]:
    """Require pixel-confirmed FXBolt geometry at each BETA26 particle age 1, 2 and 3."""
    errors: list[str] = []
    visible: list[tuple[int, dict[str, float]]] = []
    frame_ages = [age for age, _ in frames]
    expected_ages = [1, 2, 3]
    if frame_ages != expected_ages:
        errors.append(f"expected exactly FXBolt frames for ages {expected_ages}, got {frame_ages}")
    for age, path in frames:
        frame_errors, candidates = _bolt_segment_candidates(path, baseline_path, True, roi)
        errors.extend(f"FXBolt age={age}: {error}" for error in frame_errors)
        if candidates:
            visible.append((age, max(candidates, key=lambda item: item["length"])))
        else:
            errors.append(f"FXBolt age={age}: no captured framebuffer contains an elongated Aer-yellow segment")
    visible_ages = [age for age, _ in visible]
    if visible_ages != expected_ages:
        errors.append(f"pixel-confirmed FXBolt ages are {visible_ages}; expected {expected_ages}")
    if visible_ages == expected_ages:
        signal = [candidate["integrated_aer_signal_per_length"] for _, candidate in visible]
        if not (
            signal[0] >= signal[1] * 1.2
            and signal[1] >= signal[2] * 1.2
        ):
            errors.append(
                "FXBolt integrated Aer signal per projected length does not show the required 20% BETA26 age-1 > age-2 > age-3 fade: "
                + ", ".join(
                    f"age {age}={candidate['integrated_aer_signal_per_length']:.1f} "
                    f"(median={candidate['median_aer_delta']:.1f})"
                    for age, candidate in visible
                )
            )
    expiry_errors, expiry_metrics = verify_bolt_segment(expiry_path, False, baseline_path, roi)
    errors.extend(expiry_errors)
    return errors, visible, expiry_metrics

def _first(pattern: str, text: str):
    return re.search(pattern, text)


def _crop_pixel_difference(left: Path, right: Path, temporary: Path) -> int:
    left_crop = temporary / "left-roi.png"
    right_crop = temporary / "right-roi.png"
    for source, target in ((left, left_crop), (right, right_crop)):
        result = subprocess.run(
            ["convert", str(source), "-crop", "360x320+332+340", "+repage", str(target)],
            capture_output=True,
            check=False,
        )
        if result.returncode != 0:
            detail = result.stderr.decode("utf-8", errors="replace").strip()
            raise RuntimeError(f"cannot crop video frame {source.name}: {detail}")
    result = subprocess.run(
        ["compare", "-metric", "AE", "-fuzz", "4%", str(left_crop), str(right_crop), "null:"],
        capture_output=True,
        check=False,
    )
    detail = (result.stderr or result.stdout).decode("utf-8", errors="replace")
    match = re.search(r"\b(\d+)\b", detail)
    if match is None:
        raise RuntimeError(f"ImageMagick returned no AE metric for {left.name}: {detail.strip()}")
    return int(match.group(1))


def _extract_video_frame(video: Path, frame_index: int, output: Path) -> None:
    result = subprocess.run(
        [
            "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
            "-i", str(video), "-vf", f"select=eq(n\\,{frame_index})",
            "-fps_mode", "passthrough", "-frames:v", "1", str(output),
        ],
        capture_output=True,
        check=False,
    )
    if result.returncode != 0 or not output.is_file() or output.stat().st_size < 128:
        detail = result.stderr.decode("utf-8", errors="replace").strip()
        raise RuntimeError(f"ffmpeg could not extract video frame {frame_index}: {detail}")


def _video_clock_fields(status_text: str) -> tuple[tuple[int, int] | None, str | None]:
    """Read the monotonic-to-wall-clock offset used by X11's wall-clock packet PTS."""
    started = _first(
        r"(?m)^WISP_ZAP_VIDEO_STARTED=YES wallClockOffsetNs=(-?\d+) "
        r"progressFrameCount=(\d+) frameRate=(\d+)$",
        status_text,
    )
    if started is None:
        return None, "missing X11 wall-clock timestamp offset"
    end_offset = _first(
        r"(?m)^WISP_ZAP_VIDEO_CLOCK_END_OFFSET_NS=(-?\d+)$",
        status_text,
    )
    if end_offset is None:
        return None, "missing end-of-capture wall-clock offset sample"
    offset_ns, frame_count, frame_rate = map(int, started.groups())
    end_offset_ns = int(end_offset.group(1))
    if frame_count < 5 or frame_rate != 60:
        return None, (
            "invalid X11 video readiness fields: "
            f"progressFrameCount={frame_count} frameRate={frame_rate}"
        )
    if abs(end_offset_ns - offset_ns) > 5_000_000:
        return None, (
            "system wall-clock offset changed during Wisp capture: "
            f"start={offset_ns} end={end_offset_ns}"
        )
    return (offset_ns, frame_rate), None


def _nearest_video_frame_index(frame_times_ns: list[int], target_ns: int) -> int:
    index = bisect.bisect_left(frame_times_ns, target_ns)
    if index <= 0:
        return 0
    if index >= len(frame_times_ns):
        return len(frame_times_ns) - 1
    before = index - 1
    return before if target_ns - frame_times_ns[before] <= frame_times_ns[index] - target_ns else index


def extract_video_frames(status_file: Path, video_file: Path, screenshot_dir: Path) -> list[str]:
    """Extract the three real render ages from the continuous X11 recording."""
    errors: list[str] = []
    status_text = status_file.read_text(encoding="utf-8", errors="replace")
    started, started_error = _video_clock_fields(status_text)
    side_view = _first(
        r"(?m)^WISP_CAMERA_SIDE_VIEW=YES id=(\d+) monotonicNs=(\d+)$",
        status_text,
    )
    side_view_rendered = _first(
        r"(?m)^WISP_CAMERA_SIDE_VIEW_RENDERED=YES id=(\d+) beamYaw=([-0-9.]+) beamPitch=([-0-9.]+) "
        r"yaw=([-0-9.]+) pitch=([-0-9.]+) cameraType=THIRD_PERSON_BACK cameraDistance=([0-9.]+) monotonicNs=(\d+) wallClockNs=(\d+)$",
        status_text,
    )
    payload = _first(
        r"(?m)^WISP_ZAP_PAYLOAD_RECEIVED=YES source=(\d+) target=(\d+) createdAt=(\d+) monotonicNs=(\d+) wallClockNs=(\d+)$",
        status_text,
    )
    observed = re.findall(
        r"(?m)^WISP_ZAP_FRAME_OBSERVED=YES source=(\d+) createdAt=(\d+) ageTick=(\d+) "
        r"wispTick=(\d+) observedAtMonotonicNs=(\d+) observedAtWallClockNs=(\d+)$",
        status_text,
    )
    expired = _first(
        r"(?m)^WISP_ZAP_EFFECT_EXPIRED=YES source=(\d+) target=(\d+) createdAt=(\d+) monotonicNs=(\d+) wallClockNs=(\d+)$",
        status_text,
    )
    if started_error is not None:
        errors.append(started_error)
    if "WISP_ZAP_VIDEO_STOPPED=YES" not in status_text:
        errors.append("continuous Wisp video was not stopped cleanly before extraction")
    if len(observed) != 3:
        errors.append(f"expected three wall-clock timestamped Wisp render observations, got {len(observed)}")
    if side_view is None:
        errors.append("missing attack-event side-view monotonic timestamp")
    if side_view_rendered is None:
        errors.append("missing AFTER_ENTITIES third-person side-view confirmation with wall-clock timestamp")
    if payload is None:
        errors.append("missing client zap-payload monotonic/wall-clock timestamps")
    if expired is None:
        errors.append("missing wall-clock Wisp expiry timestamp")
    if started is None or side_view is None or side_view_rendered is None or payload is None or expired is None or len(observed) != 3 or errors:
        return errors

    if side_view.group(1) != payload.group(1) or side_view_rendered.group(1) != payload.group(1):
        errors.append("side-view camera and zap payload belong to different Wisp source IDs")
    side_view_ns = int(side_view.group(2))
    side_view_rendered_ns = int(side_view_rendered.group(7))
    side_view_rendered_wall_ns = int(side_view_rendered.group(8))
    payload_ns = int(payload.group(4))
    payload_wall_ns = int(payload.group(5))
    observed_ns = [int(frame[4]) for frame in observed]
    observed_wall_ns = [int(frame[5]) for frame in observed]
    expired_ns = int(expired.group(4))
    expired_wall_ns = int(expired.group(5))
    if expired.group(1) != payload.group(1) or expired.group(2) != payload.group(2) or expired.group(3) != payload.group(3):
        errors.append("Wisp expiry timestamp belongs to a different source/target/createdAt event")
    if side_view_ns >= side_view_rendered_ns:
        errors.append("AFTER_ENTITIES side-view confirmation did not follow the AttackEntityEvent camera switch")
    if side_view_rendered_ns >= payload_ns:
        errors.append("third-person side-view frame was not confirmed before zap payload receipt")
    monotonic_events = [side_view_ns, side_view_rendered_ns, payload_ns, *observed_ns, expired_ns]
    if any(right <= left for left, right in zip(monotonic_events, monotonic_events[1:])):
        errors.append("Java monotonic Wisp smoke timestamps are not strictly increasing within one JVM")
    wall_clock_events = [side_view_rendered_wall_ns, payload_wall_ns, *observed_wall_ns, expired_wall_ns]
    if any(right <= left for left, right in zip(wall_clock_events, wall_clock_events[1:])):
        errors.append("cross-process wall-clock Wisp smoke timestamps are not strictly increasing")
    beam_yaw, beam_pitch, rendered_yaw, rendered_pitch, camera_distance = map(float, side_view_rendered.groups()[1:6])
    yaw_delta = (rendered_yaw - beam_yaw + 180.0) % 360.0 - 180.0
    expected_pitch = expected_side_view_pitch(beam_pitch)
    separation = side_view_beam_separation(beam_yaw, beam_pitch, rendered_yaw, rendered_pitch)
    if abs(yaw_delta - 85.0) > 1.0:
        errors.append(f"rendered side-view yaw is not 85 degrees from the zap axis: {yaw_delta:.2f}")
    if abs(rendered_pitch - expected_pitch) > 1.0:
        errors.append(
            f"rendered side-view pitch does not frame the beam midpoint: "
            f"actual={rendered_pitch:.2f} expected={expected_pitch:.2f}"
        )
    if not 35.0 <= separation <= 145.0:
        errors.append(f"rendered camera is not broadside to the beam axis: separation={separation:.2f} degrees")
    if abs(beam_pitch) > 10.0:
        errors.append(f"smoke fixture beam is not near-horizontal: beamPitch={beam_pitch:.2f} degrees")
    if camera_distance < 3.0:
        errors.append(f"third-person side-view camera was obstructed/too close: {camera_distance:.2f} blocks")
    if [int(frame[2]) for frame in observed] != [1, 2, 3]:
        errors.append("timestamped Wisp render observations are not ages 1, 2, 3")
    if len({(frame[0], frame[1]) for frame in observed}) != 1:
        errors.append("timestamped Wisp observations do not belong to one source/createdAt event")
    if len({frame[3] for frame in observed}) != 3:
        errors.append("timestamped Wisp observations do not use three distinct Wisp ticks")
    observed_ns = [int(frame[4]) for frame in observed]
    if observed_ns != sorted(observed_ns) or len(set(observed_ns)) != 3:
        errors.append("Wisp render observation timestamps are not strictly increasing")
    if expired_ns <= observed_ns[-1] or expired_ns <= payload_ns:
        errors.append("Wisp expiry timestamp does not follow the payload and all three render ages")
    if errors:
        return errors

    if not video_file.is_file() or video_file.stat().st_size < 1024:
        return ["continuous Wisp video is missing or empty"]
    after_expiry = screenshot_dir / "83-wisp-zap-after-expiry.png"
    if not after_expiry.is_file() or after_expiry.stat().st_size < 128:
        return ["after-expiry screenshot is required to select the closest transient video frames"]

    try:
        probe = subprocess.run(
            [
                "ffprobe", "-v", "error", "-select_streams", "v:0",
                "-show_entries", "stream=avg_frame_rate,duration,nb_frames:frame=pts_time",
                "-of", "json", str(video_file),
            ],
            capture_output=True,
            check=False,
        )
        if probe.returncode != 0:
            detail = probe.stderr.decode("utf-8", errors="replace").strip()
            raise RuntimeError(f"ffprobe failed: {detail}")
        probe_data = json.loads(probe.stdout.decode("utf-8", errors="replace"))
        streams = probe_data.get("streams", [])
        frame_entries = probe_data.get("frames", [])
        if not streams:
            raise RuntimeError("video contains no video stream")
        stream = streams[0]
        fps = float(Fraction(stream["avg_frame_rate"]))
        duration = float(stream["duration"])
        frame_times_ns = [
            int(round(float(frame["pts_time"]) * 1_000_000_000))
            for frame in frame_entries
            if "pts_time" in frame
        ]
        frame_count = len(frame_times_ns)
        declared_frame_count = int(stream.get("nb_frames") or frame_count)
        if fps < 30.0 or duration <= 0.0 or frame_count < 3:
            raise RuntimeError(
                f"video timing is insufficient: fps={fps:.3f} duration={duration:.3f} frames={frame_count}"
            )
        if declared_frame_count != frame_count:
            raise RuntimeError(
                f"ffprobe frame timestamp count disagrees with stream metadata: "
                f"declared={declared_frame_count} pts={frame_count}"
            )
        if any(right <= left for left, right in zip(frame_times_ns, frame_times_ns[1:])):
            raise RuntimeError("X11 video packet PTS are not strictly increasing wall-clock timestamps")
        frame_period_ns = 1_000_000_000.0 / fps
        observed_periods = [
            right - left for left, right in zip(frame_times_ns, frame_times_ns[1:])
        ]
        if not observed_periods or abs(statistics.median(observed_periods) - frame_period_ns) > frame_period_ns * 0.2:
            raise RuntimeError(
                "X11 video packet PTS cadence does not match the requested capture rate: "
                f"median={statistics.median(observed_periods) if observed_periods else 0} "
                f"expected={frame_period_ns:.0f}ns"
            )
        wall_clock_offset_ns, requested_rate = started
        first_frame_monotonic_ns = frame_times_ns[0] - wall_clock_offset_ns
        if first_frame_monotonic_ns <= 0:
            raise RuntimeError(
                "first captured video frame does not map to a positive monotonic timestamp"
            )
        if requested_rate != 60:
            raise RuntimeError(f"unexpected requested capture rate: {requested_rate}")

        side_view_rendered_wall_ns = int(side_view_rendered.group(8))
        payload_wall_ns = int(payload.group(5))
        observed_wall_ns = [int(frame[5]) for frame in observed]
        expired_wall_ns = int(expired.group(5))
        if frame_times_ns[0] > side_view_rendered_wall_ns:
            raise RuntimeError("render-stage side-view timestamp predates the first recorded video frame")
        if frame_times_ns[-1] + frame_period_ns < expired_wall_ns:
            raise RuntimeError("video recording ended before the authoritative Wisp expiry timestamp")
        if payload_wall_ns - side_view_rendered_wall_ns < frame_period_ns * 3.0:
            raise RuntimeError(
                "no safe pre-payload video window after the actual third-person camera frame"
            )
        baseline_first = max(0, bisect.bisect_right(frame_times_ns, side_view_rendered_wall_ns))
        baseline_last = min(
            frame_count - 1,
            bisect.bisect_left(frame_times_ns, payload_wall_ns) - 2,
        )
        if baseline_first > baseline_last:
            raise RuntimeError(
                f"no video frame between side-view setup and zap payload: "
                f"first={baseline_first} last={baseline_last}"
            )

        selected: list[tuple[int, int, int, int, int, int, str]] = []
        frame_names = {
            1: "80-wisp-zap-frame-a.png",
            2: "81-wisp-zap-frame-b.png",
            3: "82-wisp-zap-frame-c.png",
        }
        screenshot_dir.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix="tc-wisp-video-frames-") as directory:
            temporary = Path(directory)
            baseline_path = temporary / BOLT_BASELINE_SCREENSHOT
            baseline_index = baseline_last
            _extract_video_frame(video_file, baseline_index, baseline_path)
            baseline_wall_clock_ns = frame_times_ns[baseline_index]
            if not side_view_rendered_wall_ns < baseline_wall_clock_ns < payload_wall_ns:
                raise RuntimeError(
                    "selected same-camera baseline frame is not strictly after the rendered third-person side view and before zap payload"
                )
            # Use the latest safe pre-payload frame, not the first frame that
            # happens to contain the moving Wisp billboard. The source may fly
            # out of view during BETA26's wind-up; the camera stays fixed and
            # the baseline must match the player/platform scene at zap time.
            shutil.copyfile(baseline_path, screenshot_dir / BOLT_BASELINE_SCREENSHOT)

            window_bounds: list[tuple[int, int, int]] = []
            age_candidate_sets: list[list[tuple[int, dict[str, float], Path]]] = []
            frame_cache: dict[int, tuple[Path, dict[str, float]] | None] = {}
            for event_index, (source_id, created_at, age_tick, wisp_tick, observed_at, observed_at_wall) in enumerate(observed):
                event_wall_ns = int(observed_at_wall)
                if event_wall_ns != observed_wall_ns[event_index]:
                    raise RuntimeError(f"age={age_tick} wall-clock marker disagrees with parsed event timestamp")
                if (
                    event_wall_ns < frame_times_ns[0]
                    or event_wall_ns >= expired_wall_ns
                    or event_wall_ns >= frame_times_ns[-1] + frame_period_ns
                ):
                    raise RuntimeError(
                        f"age={age_tick} observation lies outside the recorded wall-clock video: "
                        f"event={event_wall_ns} expiry={expired_wall_ns} "
                        f"video={frame_times_ns[0]}..{frame_times_ns[-1]}"
                    )

                # The render marker is emitted after endBatch submits geometry, not
                # when the compositor presents it. On the real 60-Hz client the
                # framebuffer appeared 2–3 refreshes later, sometimes after the
                # next 20-Hz age marker. Search a bounded, overlapping presentation
                # window; the joint triplet below still requires distinct increasing
                # frames, the same source/event, and the original BETA26 fade order.
                latest_presentation_ns = min(
                    event_wall_ns + int(round(frame_period_ns * MAX_BOLT_PRESENTATION_LAG_FRAMES)),
                    expired_wall_ns - 1,
                )
                candidate_start = max(0, bisect.bisect_left(frame_times_ns, event_wall_ns))
                end_index_exclusive = min(
                    frame_count,
                    bisect.bisect_right(frame_times_ns, latest_presentation_ns),
                )
                window_size = end_index_exclusive - candidate_start
                if window_size <= 0:
                    raise RuntimeError(
                        f"no video frame in Wisp age={age_tick} presentation window "
                        f"[{candidate_start},{end_index_exclusive})"
                    )
                if window_size > 12:
                    raise RuntimeError(
                        f"Wisp age={age_tick} presentation window is too broad: "
                        f"[{candidate_start},{end_index_exclusive}) spans {window_size} frames"
                    )
                window_bounds.append((int(age_tick), candidate_start, end_index_exclusive))

                candidates: list[tuple[int, dict[str, float], Path]] = []
                for index in range(candidate_start, end_index_exclusive):
                    if index not in frame_cache:
                        candidate = temporary / f"wisp-presented-frame-{index}.png"
                        _extract_video_frame(video_file, index, candidate)
                        frame_errors, bolt_candidates = _bolt_segment_candidates(
                            candidate, baseline_path, True, BOLT_CAPTURE_ROI
                        )
                        if frame_errors:
                            raise RuntimeError(
                                f"cannot inspect Wisp age={age_tick} video frame {index}: "
                                f"{'; '.join(frame_errors)}"
                            )
                        frame_cache[index] = (
                            (candidate, max(bolt_candidates, key=lambda item: (item["length"], item["pixels"])))
                            if bolt_candidates else None
                        )
                    cached = frame_cache[index]
                    if cached is not None:
                        candidate, bolt = cached
                        candidates.append((index, bolt, candidate))
                if not candidates:
                    raise RuntimeError(
                        f"no pixel-confirmed additive Aer FXBolt at age={age_tick} "
                        f"within {MAX_BOLT_PRESENTATION_LAG_FRAMES} presentation frames "
                        f"of its AFTER_ENTITIES submission"
                    )
                age_candidate_sets.append(candidates)

            if len(age_candidate_sets) != 3:
                raise RuntimeError(f"expected three Wisp presentation candidate sets, got {len(age_candidate_sets)}")

            best_triplet = None
            for age_one in age_candidate_sets[0]:
                for age_two in age_candidate_sets[1]:
                    if age_two[0] <= age_one[0]:
                        continue
                    for age_three in age_candidate_sets[2]:
                        if age_three[0] <= age_two[0]:
                            continue
                        records = (age_one, age_two, age_three)
                        signals = tuple(
                            record[1]["integrated_aer_signal_per_length"]
                            for record in records
                        )
                        if not (
                            signals[0] >= signals[1] * 1.2
                            and signals[1] >= signals[2] * 1.2
                        ):
                            continue
                        lags = tuple(
                            (frame_times_ns[record[0]] - int(event[5])) / frame_period_ns
                            for record, event in zip(records, observed)
                        )
                        if any(lag < 0.0 or lag > MAX_BOLT_PRESENTATION_LAG_FRAMES for lag in lags):
                            continue
                        fade_margin = min(
                            signals[0] / (signals[1] * 1.2),
                            signals[1] / (signals[2] * 1.2),
                        )
                        total_length = sum(record[1]["length"] for record in records)
                        indices = tuple(record[0] for record in records)
                        score = (
                            max(lags) - min(lags),
                            sum(lags),
                            -fade_margin,
                            -total_length,
                            indices,
                        )
                        if best_triplet is None or score < best_triplet[0]:
                            best_triplet = (score, records, lags)

            if best_triplet is None:
                counts = [len(candidates) for candidates in age_candidate_sets]
                raise RuntimeError(
                    "no distinct increasing Wisp framebuffer triplet satisfies the BETA26 "
                    f"age-1 > age-2 > age-3 fade within {MAX_BOLT_PRESENTATION_LAG_FRAMES} "
                    f"presentation frames; pixel candidates per age={counts}"
                )

            _, best_records, presentation_lags = best_triplet
            selected: list[tuple[int, int, int, int, int, int, str]] = []
            for event, record, lag_frames in zip(observed, best_records, presentation_lags):
                source_id, created_at, age_tick, wisp_tick, _, _ = event
                selected_index, _, selected_path = record
                difference = _crop_pixel_difference(selected_path, after_expiry, temporary)
                selected.append(
                    (
                        int(source_id), int(created_at), int(age_tick), int(wisp_tick),
                        selected_index, difference, str(selected_path),
                    )
                )
            frame_indices = [frame[4] for frame in selected]
            if frame_indices != sorted(frame_indices) or len(set(frame_indices)) != 3:
                raise RuntimeError(f"selected video frame indices are not distinct/increasing: {frame_indices}")
            frame_indices = [frame[4] for frame in selected]
            if frame_indices != sorted(frame_indices) or len(set(frame_indices)) != 3:
                raise RuntimeError(f"selected video frame indices are not distinct/increasing: {frame_indices}")
            capture_markers: list[str] = [
                f"WISP_ZAP_VIDEO_FIRST_FRAME_MONOTONIC_NS={first_frame_monotonic_ns}",
                f"WISP_ZAP_VIDEO_FIRST_FRAME_WALL_CLOCK_NS={frame_times_ns[0]}",
                "WISP_ZAP_BASELINE_CAPTURE=THIRD_PERSON_BACK_SIDE_ON_BEFORE_PAYLOAD",
                f"WISP_ZAP_BASELINE_FRAME_FROM_VIDEO=YES source={payload.group(1)} "
                f"frameIndex={baseline_index} wallClockNs={baseline_wall_clock_ns}",
            ]
            for age_tick, first_index, end_index_exclusive in window_bounds:
                capture_markers.append(
                    f"WISP_ZAP_VIDEO_AGE_WINDOW=YES source={payload.group(1)} createdAt={payload.group(3)} "
                    f"ageTick={age_tick} firstFrame={first_index} endExclusive={end_index_exclusive}"
                )
            for (_, _, age_tick, _, frame_index, _, _), lag_frames in zip(selected, presentation_lags):
                capture_markers.append(
                    f"WISP_ZAP_VIDEO_PRESENTATION_LAG=YES source={payload.group(1)} "
                    f"createdAt={payload.group(3)} ageTick={age_tick} frameIndex={frame_index} "
                    f"lagFrames={lag_frames:.2f} maxFrames={MAX_BOLT_PRESENTATION_LAG_FRAMES}"
                )
            if selected[0][4] <= baseline_index:
                raise RuntimeError(
                    f"pre-payload baseline frame {baseline_index} is not before age-1 frame {selected[0][4]}"
                )
            for source_id, created_at, age_tick, wisp_tick, frame_index, difference, selected_path in selected:
                shutil.copyfile(selected_path, screenshot_dir / frame_names[age_tick])
                capture_markers.append(
                    f"WISP_ZAP_FRAME_CAPTURE=YES source={source_id} createdAt={created_at} "
                    f"ageTick={age_tick} wispTick={wisp_tick}"
                )
                capture_markers.append(
                    f"WISP_ZAP_VIDEO_FRAME_INDEX=YES source={source_id} createdAt={created_at} "
                    f"ageTick={age_tick} frameIndex={frame_index} diff={difference}"
                )
        with status_file.open("a", encoding="utf-8") as status:
            status.write("\n" + "\n".join(capture_markers) + "\n")
        return []
    except (FileNotFoundError, KeyError, ValueError, ZeroDivisionError, RuntimeError, json.JSONDecodeError) as error:
        return [str(error)]


def _attackable_frame_for_input(log_text: str, attack_input):
    """Select the latest same-ID AFTER_LEVEL EntityHitResult within two ticks before the click."""
    if attack_input is None:
        return None
    pattern = re.compile(
        r"TC_SMOKE_WISP_FRAME_COMPLETE=YES id=(\d+) tick=(\d+) gameTime=(\d+) playerTick=(\d+) "
        r"hitType=ENTITY targetId=(\d+) targetType=thaumcraft:wisp blockPos=none"
    )
    candidates = [
        frame
        for frame in pattern.finditer(log_text)
        if frame.group(1) == attack_input.group(1)
        and 0 <= int(attack_input.group(4)) - int(frame.group(3)) <= 2
        and 0 <= int(attack_input.group(5)) - int(frame.group(4)) <= 2
        and frame.start() < attack_input.start()
    ]
    if not candidates:
        return None
    latest_key = max(
        (int(frame.group(3)), int(frame.group(4)), int(frame.group(2)))
        for frame in candidates
    )
    latest = [
        frame
        for frame in candidates
        if (int(frame.group(3)), int(frame.group(4)), int(frame.group(2))) == latest_key
    ]
    return latest[0] if len(latest) == 1 else None


def _input_correlated_frame_for_input(log_text: str, attack_input):
    """Select the unique completed camera frame at the actual InputEvent gameTime/playerTick."""
    if attack_input is None:
        return None
    pattern = re.compile(
        r"TC_SMOKE_WISP_FRAME_COMPLETE=YES id=(\d+) tick=(\d+) gameTime=(\d+) playerTick=(\d+) "
    )
    candidates = [
        frame
        for frame in pattern.finditer(log_text)
        if frame.group(1) == attack_input.group(1)
        and frame.group(3) == attack_input.group(4)
        and 0 <= int(attack_input.group(5)) - int(frame.group(4)) <= 1
        and frame.start() < attack_input.start()
    ]
    return candidates[0] if len(candidates) == 1 else None


def verify(log_text: str, status_text: str, screenshot_dir: Path) -> list[str]:
    errors: list[str] = []

    attack_input = _first(
        r"TC_SMOKE_WISP_ATTACK_INPUT=YES targetWisp=true targetId=(\d+) targetType=thaumcraft:wisp hitType=ENTITY distance=([0-9.]+) hitDistance=([0-9.]+) gameTime=(\d+) blockPos=none tick=(\d+) monotonicNs=(\d+)",
        log_text,
    )
    client_attack = _first(
        r"TC_SMOKE_WISP_CLIENT_ATTACK=YES player=(\d+) target=(\d+) tick=(\d+) distance=([0-9.]+) gameTime=(\d+)",
        log_text,
    )
    hurt = _first(
        r"TC_SMOKE_WISP_HURT=YES accepted=true source=(\d+) attacker=(\d+) amount=([0-9.]+) health=([0-9.]+)",
        log_text,
    )
    hit = _first(
        r"TC_SMOKE_WISP_TARGET_SET=YES source=(\d+) target=(\d+) aspect=aer",
        log_text,
    )
    sent = _first(
        r"TC_SMOKE_WISP_ZAP_SENT=YES source=(\d+) target=(\d+) aspect=aer",
        log_text,
    )
    received = _first(
        r"TC_SMOKE_WISP_ZAP_PAYLOAD_RECEIVED=YES source=(\d+) target=(\d+) color=#([0-9A-Fa-f]{6}) "
        r"createdAt=(\d+) clientGameTime=(\d+) monotonicNs=(\d+)",
        log_text,
    )
    wisp_camera = _first(
        r"TC_SMOKE_WISP_CAMERA=YES id=(\d+) aimTarget=render_safe_quarter tick=(\d+)",
        log_text,
    )
    camera_stopped = _first(
        r"TC_SMOKE_WISP_CAMERA_TRACKING_STOPPED=YES id=(\d+)", log_text
    )
    side_view = _first(
        r"TC_SMOKE_WISP_CAMERA_SIDE_VIEW=YES id=(\d+) beamYaw=(-?[0-9.]+) beamPitch=(-?[0-9.]+) "
        r"yaw=(-?[0-9.]+) pitch=(-?[0-9.]+) cameraType=THIRD_PERSON_BACK monotonicNs=(\d+)", log_text
    )
    side_view_rendered = _first(
        r"TC_SMOKE_WISP_SIDE_VIEW_RENDERED=YES id=(\d+) beamYaw=(-?[0-9.]+) beamPitch=(-?[0-9.]+) "
        r"yaw=(-?[0-9.]+) pitch=(-?[0-9.]+) cameraType=THIRD_PERSON_BACK cameraDistance=([0-9.]+) monotonicNs=(\d+)", log_text
    )
    pre_attack_track = _first(
        r"TC_SMOKE_WISP_CAMERA_TRACK_PRE_ATTACK=YES id=(\d+) tick=(\d+) gameTime=(\d+)",
        log_text,
    )
    wisp_rendered = _first(
        r"TC_SMOKE_WISP_RENDERED=YES id=(\d+) aspect=aer tick=(\d+)",
        log_text,
    )
    wisp_frame_complete = _first(
        r"TC_SMOKE_WISP_FRAME_COMPLETE=YES id=(\d+) tick=(\d+)",
        log_text,
    )
    attackable_frame = _attackable_frame_for_input(log_text, attack_input)
    input_correlated_frame = _input_correlated_frame_for_input(log_text, attack_input)
    rendered = _first(
        r"TC_SMOKE_WISP_ZAP_RENDERED=YES source=(\d+) target=(\d+) points=(\d+) age=([0-9.]+) stage=AFTER_ENTITIES"
        r" texture=thaumcraft:textures/misc/essentia\.png blend=SRC_ALPHA_ONE depthWrite=OFF",
        log_text,
    )

    for label, match in (("client Wisp camera sample", wisp_camera),
                         ("pre-attack Wisp camera tracking", pre_attack_track),
                         ("camera aim lock stopped after real hit", camera_stopped),
                         ("third-person-back side-view camera", side_view),
                         ("rendered third-person side-view frame", side_view_rendered),
                         ("client Wisp entity renderer", wisp_rendered),
                         ("completed level render frame", wisp_frame_complete),
                         ("recent pre-input Wisp EntityHitResult frame", attackable_frame),
                         ("completed camera frame correlated to the exact InputEvent", input_correlated_frame),
                         ("client attack input/hit result", attack_input),
                         ("client selected attack target", client_attack),
                         ("server accepted damage", hurt),
                         ("player hit/target", hit), ("server payload send", sent),
                         ("client payload receive", received), ("client additive render", rendered)):
        if match is None:
            errors.append(f"missing real gameplay/render evidence: {label}")

    if client_attack and camera_stopped and camera_stopped.group(1) != client_attack.group(2):
        errors.append("camera aim lock stopped for a different Wisp than the real client attack")
    if camera_stopped and side_view and camera_stopped.group(1) != side_view.group(1):
        errors.append("side-view camera sample belongs to a different Wisp than the stopped tracker")
    if side_view and received:
        if side_view.group(1) != received.group(1):
            errors.append("side-view camera and zap payload refer to different source entities")
        if int(side_view.group(6)) >= int(received.group(6)):
            errors.append("side-view camera was selected after the client received the zap payload")
    if side_view and side_view_rendered:
        if side_view.group(1) != side_view_rendered.group(1):
            errors.append("rendered side-view frame belongs to a different Wisp than the attack camera switch")
        if int(side_view.group(6)) >= int(side_view_rendered.group(7)):
            errors.append("rendered third-person side-view frame predates the attack camera switch")
    if side_view_rendered and received and int(side_view_rendered.group(7)) >= int(received.group(6)):
        errors.append("rendered third-person side-view frame was selected after the client received the zap payload")
    if side_view:
        beam_yaw = float(side_view.group(2))
        beam_pitch = float(side_view.group(3))
        yaw = float(side_view.group(4))
        pitch = float(side_view.group(5))
        yaw_delta = (yaw - beam_yaw + 180.0) % 360.0 - 180.0
        expected_pitch = expected_side_view_pitch(beam_pitch)
        separation = side_view_beam_separation(beam_yaw, beam_pitch, yaw, pitch)
        if abs(yaw_delta - 85.0) > 1.0 or abs(pitch - expected_pitch) > 1.0 or not 35.0 <= separation <= 145.0 or abs(beam_pitch) > 10.0:
            errors.append(
                f"camera must frame the beam midpoint with a broadside view: beamYaw={beam_yaw:.2f} "
                f"beamPitch={beam_pitch:.2f} yaw={yaw:.2f} pitch={pitch:.2f} "
                f"expectedPitch={expected_pitch:.2f} separation={separation:.2f}"
            )
    if side_view_rendered:
        rendered_beam_yaw = float(side_view_rendered.group(2))
        rendered_beam_pitch = float(side_view_rendered.group(3))
        rendered_yaw = float(side_view_rendered.group(4))
        rendered_pitch = float(side_view_rendered.group(5))
        rendered_distance = float(side_view_rendered.group(6))
        expected_rendered_pitch = expected_side_view_pitch(rendered_beam_pitch)
        rendered_delta = (rendered_yaw - rendered_beam_yaw + 180.0) % 360.0 - 180.0
        rendered_separation = side_view_beam_separation(
            rendered_beam_yaw, rendered_beam_pitch, rendered_yaw, rendered_pitch
        )
        if (abs(rendered_delta - 85.0) > 1.0
                or abs(rendered_pitch - expected_rendered_pitch) > 1.0
                or not 35.0 <= rendered_separation <= 145.0
                or abs(rendered_beam_pitch) > 10.0):
            errors.append("render-stage camera did not preserve broadside yaw and beam-midpoint pitch")
        if rendered_distance < 3.0:
            errors.append(f"render-stage third-person camera distance is too short: {rendered_distance:.2f}")
    if wisp_camera and wisp_rendered:
        if wisp_camera.group(1) != wisp_rendered.group(1):
            errors.append("camera sample and rendered Wisp use different entity IDs")
        if wisp_camera.group(2) != wisp_rendered.group(2):
            errors.append("camera sample and rendered Wisp are from different ticks")
    if wisp_rendered and wisp_frame_complete:
        if wisp_rendered.group(1) != wisp_frame_complete.group(1):
            errors.append("completed level frame and rendered Wisp use different entity IDs")
        if wisp_rendered.group(2) != wisp_frame_complete.group(2):
            errors.append("completed level frame and rendered Wisp use different ticks")
    if wisp_rendered and hit and wisp_rendered.group(1) != hit.group(1):
        errors.append("rendered Wisp and player-hit source use different entity IDs")
    if attack_input and wisp_rendered and attack_input.group(1) != wisp_rendered.group(1):
        errors.append("client hit result did not select the rendered Wisp")
    if attackable_frame:
        if attackable_frame.group(1) != attackable_frame.group(5):
            errors.append("AFTER_LEVEL EntityHitResult ID differs from the rendered Wisp ID")
        if wisp_rendered and attackable_frame.group(1) != wisp_rendered.group(1):
            errors.append("attackable AFTER_LEVEL frame belongs to a different Wisp")
        if attack_input:
            if attackable_frame.group(1) != attack_input.group(1):
                errors.append("pre-click AFTER_LEVEL frame and real InputEvent selected different Wisps")
            game_time_delta = int(attack_input.group(4)) - int(attackable_frame.group(3))
            if game_time_delta < 0 or game_time_delta > 2:
                errors.append(
                    "real InputEvent did not follow a same-ID Wisp EntityHitResult within two game ticks: "
                    f"frameGameTime={attackable_frame.group(3)} clickGameTime={attack_input.group(4)}"
                )
            player_tick_delta = int(attack_input.group(5)) - int(attackable_frame.group(4))
            if player_tick_delta < 0 or player_tick_delta > 2:
                errors.append(
                    "real InputEvent did not follow its attackable Wisp frame within two player ticks: "
                    f"framePlayerTick={attackable_frame.group(4)} clickPlayerTick={attack_input.group(5)}"
                )
            frame_position = log_text.find(attackable_frame.group(0))
            input_position = log_text.find(attack_input.group(0))
            if frame_position < 0 or input_position < frame_position:
                errors.append("real click occurred before the matching pre-click attackable AFTER_LEVEL frame")
    if attackable_frame is None:
        errors.append("no recent completed frame exposed the live Wisp before the real click")
    if input_correlated_frame is None:
        errors.append("no completed camera frame correlated to the exact attack InputEvent")
    elif attack_input:
        if input_correlated_frame.group(1) != attack_input.group(1):
            errors.append("InputEvent-correlated camera frame belongs to a different Wisp")
        if input_correlated_frame.group(3) != attack_input.group(4):
            errors.append("InputEvent-correlated camera frame has a different level gameTime")
        input_frame_tick_delta = int(attack_input.group(5)) - int(input_correlated_frame.group(4))
        if input_frame_tick_delta < 0 or input_frame_tick_delta > 1:
            errors.append("InputEvent-correlated camera frame is more than one player tick away")
        frame_position = log_text.find(input_correlated_frame.group(0))
        input_position = log_text.find(attack_input.group(0))
        if frame_position < 0 or input_position < frame_position:
            errors.append("real InputEvent occurred before its correlated completed camera frame")
        if client_attack and (
            input_correlated_frame.group(2) != client_attack.group(3)
            or input_correlated_frame.group(3) != client_attack.group(5)
        ):
            errors.append("completed camera frame and AttackEntityEvent use different Wisp ticks/gameTime")
    if attack_input and client_attack and attack_input.group(1) != client_attack.group(2):
        errors.append("client hit result and AttackEntityEvent selected different entities")
    if attack_input and client_attack:
        client_game_time_delta = int(client_attack.group(5)) - int(attack_input.group(4))
        if client_game_time_delta < 0 or client_game_time_delta > 1:
            errors.append("AttackEntityEvent was not emitted in the same or immediately following game tick")
    if client_attack and hurt and client_attack.group(1, 2) != hurt.group(2, 1):
        errors.append("client AttackEntityEvent and server hurt callback use different player/Wisp IDs")
    if hurt and hit and hurt.group(1, 2) != hit.group(1, 2):
        errors.append("server accepted-damage callback and target acquisition use different IDs")
    if attack_input and float(attack_input.group(3)) > 3.01:
        errors.append("vanilla eye-to-hit-point distance exceeds the 3-block melee reach")
    if attack_input and side_view and int(attack_input.group(6)) >= int(side_view.group(6)):
        errors.append("attack-input timestamp must precede the smoke camera side-view switch")
    if attack_input:
        input_ns_status = _first(r"(?m)^WISP_ATTACK_INPUT_FRAME_MONOTONIC_NS=(\d+)$", status_text)
        hit_distance_status = _first(r"(?m)^WISP_ATTACK_INPUT_FRAME_HIT_DISTANCE=([0-9.]+)$", status_text)
        video_offset_status = _first(r"(?m)^WISP_ATTACK_INPUT_FRAME_VIDEO_OFFSET=([0-9.]+)$", status_text)
        if input_ns_status is None or input_ns_status.group(1) != attack_input.group(6):
            errors.append("video screenshot timestamp does not match the real attack InputEvent")
        if hit_distance_status is None or abs(float(hit_distance_status.group(1)) - float(attack_input.group(3))) > 0.001:
            errors.append("status hit distance does not match the real attack InputEvent")
        if video_offset_status is None or float(video_offset_status.group(1)) < 0.0:
            errors.append("video-derived attack frame has no valid non-negative offset")
        video_clock, video_clock_error = _video_clock_fields(status_text)
        if video_clock_error is not None:
            errors.append(video_clock_error)
        first_frame_ns_status = _first(
            r"(?m)^WISP_ZAP_VIDEO_FIRST_FRAME_MONOTONIC_NS=(\d+)$", status_text
        )
        if first_frame_ns_status is None:
            errors.append("missing monotonic timestamp for the first captured video frame")
        if (
            input_ns_status is not None
            and video_offset_status is not None
            and video_clock is not None
            and first_frame_ns_status is not None
        ):
            expected_offset = (
                int(input_ns_status.group(1)) - int(first_frame_ns_status.group(1))
            ) / 1_000_000_000.0 - 1.0 / video_clock[1]
            if abs(float(video_offset_status.group(1)) - expected_offset) > 0.001:
                errors.append(
                    "attack-input screenshot offset does not identify the final video frame before the real click: "
                    f"actual={float(video_offset_status.group(1)):.6f} expected={expected_offset:.6f}"
                )
    if hit and sent and hit.group(1, 2) != sent.group(1, 2):
        errors.append("server hit and zap payload use different source/target entity IDs")
    if sent and received and sent.group(1, 2) != received.group(1, 2):
        errors.append("server send and client receive use different source/target entity IDs")
    if received and received.group(3).upper() != "FFFF7E":
        errors.append(f"Aer color mismatch: expected FFFF7E, got {received.group(3).upper()}")
    if received and rendered and received.group(1, 2) != rendered.group(1, 2):
        errors.append("client receive and render use different source/target entity IDs")
    if rendered:
        if int(rendered.group(3)) <= 2:
            errors.append("rendered FXBolt has no interior polycone points")
        age = float(rendered.group(4))
        if not 0.0 <= age < 4.0:
            errors.append(f"FXBolt render age outside BETA26 three-tick lifetime: {age}")

    zap_frame_pattern = re.compile(
        r"TC_SMOKE_WISP_ZAP_FRAME=YES source=(\d+) target=(\d+) createdAt=(\d+) "
        r"gameTime=(\d+) wispTick=(\d+) ageTick=(\d+) age=([0-9.]+) points=(\d+) "
        r"cameraType=([A-Z_]+) stage=AFTER_ENTITIES .*?monotonicNs=(\d+)"
    )
    zap_frames = list(zap_frame_pattern.finditer(log_text))
    captured_frames = re.findall(
        r"(?m)^WISP_ZAP_FRAME_CAPTURE=YES source=(\d+) createdAt=(\d+) ageTick=(\d+) wispTick=(\d+)$",
        status_text,
    )
    observed_frames = re.findall(
        r"(?m)^WISP_ZAP_FRAME_OBSERVED=YES source=(\d+) createdAt=(\d+) ageTick=(\d+) wispTick=(\d+) observedAtMonotonicNs=(\d+)(?: observedAtWallClockNs=(\d+))?$",
        status_text,
    )
    video_indices = re.findall(
        r"(?m)^WISP_ZAP_VIDEO_FRAME_INDEX=YES source=(\d+) createdAt=(\d+) ageTick=(\d+) frameIndex=(\d+) diff=(\d+)$",
        status_text,
    )
    if len(captured_frames) != 3:
        errors.append(f"expected exactly three extracted FXBolt video frames, got {len(captured_frames)}")
    if len(observed_frames) != 3:
        errors.append(f"expected exactly three timestamped FXBolt render observations, got {len(observed_frames)}")
    if len(video_indices) != 3:
        errors.append(f"expected exactly three video frame-index records, got {len(video_indices)}")
    if len(captured_frames) == 3 and len(observed_frames) == 3:
        if [frame[:4] for frame in captured_frames] != [frame[:4] for frame in observed_frames]:
            errors.append("extracted FXBolt screenshots do not match the observed render ages/source/ticks")
        if [int(frame[2]) for frame in observed_frames] != [1, 2, 3]:
            errors.append("timestamped FXBolt observations are not consecutive ages 1, 2, 3")
        if len({(frame[0], frame[1]) for frame in observed_frames}) != 1:
            errors.append("timestamped FXBolt observations do not belong to one source/createdAt event")
        if len({frame[3] for frame in observed_frames}) != 3:
            errors.append("timestamped FXBolt observations do not use three distinct Wisp ticks")
        observed_times = [int(frame[4]) for frame in observed_frames]
        if observed_times != sorted(observed_times) or len(set(observed_times)) != 3:
            errors.append("timestamped FXBolt observations are not strictly ordered")
    if len(video_indices) == 3 and len(captured_frames) == 3:
        if [frame[:3] for frame in video_indices] != [frame[:3] for frame in captured_frames]:
            errors.append("video frame indices do not match the extracted FXBolt screenshots")
        frame_numbers = [int(frame[3]) for frame in video_indices]
        if frame_numbers != sorted(frame_numbers) or len(set(frame_numbers)) != 3:
            errors.append("extracted FXBolt video frames are not distinct/increasing")
        for _, _, age_tick, _, difference in video_indices:
            if int(difference) <= 0:
                errors.append(
                    f"age-{age_tick} video frame has no pixel difference from the post-expiry scene"
                )
    if len(captured_frames) == 3:
        expected_ages = [1, 2, 3]
        actual_ages = [int(frame[2]) for frame in captured_frames]
        if actual_ages != expected_ages:
            errors.append(f"captured FXBolt ages are not consecutive BETA26 ticks: {actual_ages}")
        if len({(frame[0], frame[1]) for frame in captured_frames}) != 1:
            errors.append("captured FXBolt frames do not belong to one source/createdAt event")
        if len({frame[3] for frame in captured_frames}) != 3:
            errors.append("captured FXBolt frames do not use three distinct completed Wisp ticks")
        for source_id, created_at, age_tick, wisp_tick in captured_frames:
            matching_frame = next(
                (
                    frame for frame in zap_frames
                    if frame.group(1) == source_id
                    and frame.group(3) == created_at
                    and frame.group(5) == wisp_tick
                    and frame.group(6) == age_tick
                ),
                None,
            )
            if matching_frame is None:
                errors.append(
                    f"captured FXBolt screenshot has no matching rendered age={age_tick} frame "
                    f"for source={source_id} createdAt={created_at} wispTick={wisp_tick}"
                )
            else:
                if int(matching_frame.group(8)) <= 2:
                    errors.append(f"FXBolt age={age_tick} frame has no interior polycone points")
                elif matching_frame.group(9) != "THIRD_PERSON_BACK":
                    errors.append(
                        f"FXBolt age={age_tick} was rendered in camera mode "
                        f"{matching_frame.group(9)}, expected THIRD_PERSON_BACK"
                    )
                matching_observation = next(
                    (
                        frame for frame in observed_frames
                        if frame[0] == source_id and frame[1] == created_at
                        and frame[2] == age_tick and frame[3] == wisp_tick
                    ),
                    None,
                )
                if matching_observation is None or int(matching_frame.group(10)) != int(matching_observation[4]):
                    errors.append(
                        f"FXBolt age={age_tick} status timestamp does not match its AFTER_ENTITIES render callback"
                    )

        if sent is not None:
            source_id, target_id = captured_frames[0][0], sent.group(2)
            created_at = captured_frames[0][1]
            payload_for_event = re.search(
                rf"TC_SMOKE_WISP_ZAP_PAYLOAD_RECEIVED=YES source={re.escape(source_id)} "
                rf"target={re.escape(target_id)} color=#FFFF7E createdAt={re.escape(created_at)} "
                rf"clientGameTime=\d+ monotonicNs=\d+",
                log_text,
            )
            rendered_for_event = re.search(
                rf"TC_SMOKE_WISP_ZAP_RENDERED=YES source={re.escape(source_id)} "
                rf"target={re.escape(target_id)} points=(\d+) age=([0-9.]+) "
                rf"stage=AFTER_ENTITIES texture=thaumcraft:textures/misc/essentia\.png blend=SRC_ALPHA_ONE depthWrite=OFF "
                rf"createdAt={re.escape(created_at)} gameTime=\d+ ageTick=\d+",
                log_text,
            )
            expired_for_event = re.search(
                rf"TC_SMOKE_WISP_ZAP_EXPIRED=YES source={re.escape(source_id)} "
                rf"target={re.escape(target_id)} createdAt={re.escape(created_at)} "
                rf"gameTime=(\d+) ageTicks=(\d+) monotonicNs=(\d+) wallClockNs=(\d+)",
                log_text,
            )
            status_expired = re.search(
                rf"(?m)^WISP_ZAP_EFFECT_EXPIRED=YES source={re.escape(source_id)} "
                rf"target={re.escape(target_id)} createdAt={re.escape(created_at)} monotonicNs=(\d+) wallClockNs=(\d+)$",
                status_text,
            )
            if payload_for_event is None:
                errors.append("captured FXBolt cycle has no matching client payload receipt")
            if rendered_for_event is None:
                errors.append("captured FXBolt cycle has no matching completed additive render batch")
            if expired_for_event is None or status_expired is None:
                errors.append("captured FXBolt cycle has no matching three-tick expiry evidence")
            else:
                expiry_game_time = int(expired_for_event.group(1))
                expiry_age_ticks = int(expired_for_event.group(2))
                status_expiry_ns = int(status_expired.group(1))
                if (status_expiry_ns != int(expired_for_event.group(3))
                        or int(status_expired.group(2)) != int(expired_for_event.group(4))):
                    errors.append("client expiry timestamps do not match the Java expiry marker")
                if received is None or status_expiry_ns <= int(received.group(6)):
                    errors.append("client-observed expiry timestamp does not follow the matching payload receipt")
                event_frames = [
                    frame for frame in zap_frames
                    if frame.group(1) == source_id and frame.group(3) == created_at
                ]
                if expiry_age_ticks < 4:
                    errors.append("FXBolt expired before the BETA26 particleMaxAge=3 boundary")
                if expiry_game_time - int(created_at) != expiry_age_ticks:
                    errors.append("FXBolt expiry gameTime and elapsed-age evidence disagree")
                late_render_frames = [
                    frame for frame in event_frames
                    if int(frame.group(6)) > 3 or float(frame.group(7)) >= 4.0
                ]
                if late_render_frames:
                    errors.append("FXBolt produced a render frame at or after its BETA26 expiry boundary")
                if event_frames and expiry_game_time <= max(int(frame.group(4)) for frame in event_frames):
                    errors.append("FXBolt cleanup was observed before its last visible render frame")

            if rendered_for_event is not None and int(rendered_for_event.group(1)) <= 2:
                errors.append("captured FXBolt render batch has no interior polycone points")

            last_capture_position = status_text.find(
                f"WISP_ZAP_FRAME_CAPTURE=YES source={source_id} createdAt={created_at} ageTick=3 "
            )
            camera_capture_position = status_text.find("WISP_RENDER_CAPTURE_VALIDATED_AFTER_HIT=YES")
            attack_input_frame_position = status_text.find("WISP_ATTACK_INPUT_FRAME=YES")
            attack_target_position = status_text.find("WISP_ATTACK_TARGET_CONFIRMED=YES")
            attack_hurt_position = status_text.find("WISP_ATTACK_HURT_ACCEPTED=YES")
            if not (
                0 <= attack_input_frame_position < attack_target_position
                < attack_hurt_position < camera_capture_position
            ):
                errors.append(
                    "real attackable-frame input must precede target/damage, and post-hoc screenshot validation must follow damage"
                )
            side_view_position = status_text.find("WISP_CAMERA_SIDE_VIEW=YES id=")
            baseline_capture_position = status_text.find(
                "WISP_ZAP_BASELINE_CAPTURE=THIRD_PERSON_BACK_SIDE_ON_BEFORE_PAYLOAD"
            )
            if not (
                0 <= attack_input_frame_position < attack_target_position
                < side_view_position < attack_hurt_position < camera_capture_position
            ):
                errors.append(
                    "side-view camera must be selected after the real attack target and before accepted damage"
                )
            if (
                baseline_capture_position < 0
                or last_capture_position < 0
                or baseline_capture_position > last_capture_position
            ):
                errors.append("FXBolt frames were not extracted after the same-camera pre-payload baseline")

            baseline_time_position = status_text.find("WISP_ZAP_TEST_TIME=MIDNIGHT")
            baseline_capture_position = status_text.find("WISP_ZAP_BASELINE_CAPTURE=BEFORE_WISP_SPAWN")
            if baseline_time_position < 0 or baseline_capture_position < 0 or baseline_time_position > baseline_capture_position:
                errors.append("night fixture time was not established before baseline screenshots")

    for marker in REQUIRED_LOG_MARKERS:
        if marker not in log_text:
            errors.append(f"missing real server world marker: {marker}")

    named_source_position = log_text.find("TC_SMOKE_WISP_NAMED_SOURCE=YES")
    base_clear_position = log_text.find("TC_SMOKE_WISP_SOURCE_BASE_CLEAR=YES")
    if named_source_position < 0 or base_clear_position < named_source_position:
        errors.append("Wisp named source was not resolved before base-cell clearance check")

    for marker in REQUIRED_STATUS:
        if marker not in status_text:
            errors.append(f"missing real-client status marker: {marker}")

    survival_confirmation_position = status_text.find(
        "WISP_SERVER_OR_CLIENT_MARKER_CONFIRMED=Set own game mode to Survival Mode line="
    )
    survival_status_position = status_text.find("TC_SMOKE_WISP_PLAYER_SURVIVAL=YES")
    staging_freeze_positions = [m.start() for m in re.finditer("WISP_CAMERA_STAGING_FREEZE=YES", status_text)]
    support_prebuilt_positions = [m.start() for m in re.finditer("WISP_CAMERA_SUPPORT_PREBUILT=YES", status_text)]
    support_platform_positions = [m.start() for m in re.finditer("WISP_CAMERA_SUPPORT_PLATFORM=YES", status_text)]
    player_support_prebuilt_positions = [m.start() for m in re.finditer("WISP_CAMERA_PLAYER_SUPPORT_PREBUILT=YES", status_text)]
    sightline_confirmation_matches = [
        match for match in re.finditer(
            r"WISP_SERVER_OR_CLIENT_MARKER_CONFIRMED=Successfully filled (\d+) block\(s\) line=(\d+)",
            status_text,
        )
        if support_platform_positions
        and match.start() > support_platform_positions[0]
    ]
    sightline_confirmation_positions = [match.start() for match in sightline_confirmation_matches]
    sightline_fill_result_matches = list(re.finditer(
        r"WISP_SIGHTLINE_FILL_RESULT=YES changed=(\d+) min=(\d+) max=(\d+)",
        status_text,
    ))
    sightline_fill_result_positions = [match.start() for match in sightline_fill_result_matches]
    sightline_clear_matches = list(re.finditer(
        r"WISP_CAMERA_SIGHTLINE_CLEAR=YES originalFloor=6,148,6\.\.14,148,14 changed=(\d+) min=(\d+) max=(\d+)",
        status_text,
    ))
    sightline_clear_positions = [match.start() for match in sightline_clear_matches]
    sightline_block_clear_positions = [m.start() for m in re.finditer("WISP_CAMERA_SIGHTLINE_BLOCK_CLEAR=YES block=11,148,9", status_text)]
    support_height_positions = [m.start() for m in re.finditer("WISP_CAMERA_LIVE_SUPPORT_HEIGHT=YES blockBelow=barrier blockTwoBelow=air", status_text)]
    live_support_positions = [m.start() for m in re.finditer("WISP_CAMERA_LIVE_SUPPORT=YES", status_text)]
    staging_release_positions = [m.start() for m in re.finditer("WISP_CAMERA_STAGING_RELEASE=YES", status_text)]
    survival_confirmation_positions = [
        m.start() for m in re.finditer(
            "WISP_SERVER_OR_CLIENT_MARKER_CONFIRMED=Set own game mode to Survival Mode line=",
            status_text,
        )
    ]
    survival_status_positions = [m.start() for m in re.finditer("TC_SMOKE_WISP_PLAYER_SURVIVAL=YES", status_text)]
    attempt_counts = (
        len(staging_freeze_positions),
        len(support_prebuilt_positions),
        len(support_platform_positions),
        len(player_support_prebuilt_positions),
        len(live_support_positions),
        len(sightline_confirmation_positions),
        len(sightline_fill_result_positions),
        len(sightline_clear_positions),
        len(sightline_block_clear_positions),
        len(support_height_positions),
        len(survival_confirmation_positions),
        len(survival_status_positions),
        len(staging_release_positions),
    )
    if any(count != 1 for count in attempt_counts):
        errors.append("Wisp smoke must stage once, prebuild the Wisp-relative player support before teleport, confirm live support, clear the full sightline plane, verify the blocker and one-block support height, enter Survival once, and release once after the accepted hit")
    else:
        confirmed_count = int(sightline_confirmation_matches[0].group(1))
        result_count = int(sightline_fill_result_matches[0].group(1))
        result_min = int(sightline_fill_result_matches[0].group(2))
        result_max = int(sightline_fill_result_matches[0].group(3))
        clear_count = int(sightline_clear_matches[0].group(1))
        clear_min = int(sightline_clear_matches[0].group(2))
        clear_max = int(sightline_clear_matches[0].group(3))
        if (
            result_min != 81
            or result_max != 81
            or clear_min != 81
            or clear_max != 81
            or confirmed_count != 81
            or confirmed_count != result_count
            or result_count != clear_count
        ):
            errors.append("sightline clear must replace all 81 blocks and match the server response")
        positions = (
            staging_freeze_positions[0],
            support_prebuilt_positions[0],
            support_platform_positions[0],
            player_support_prebuilt_positions[0],
            live_support_positions[0],
            sightline_confirmation_positions[0],
            sightline_fill_result_positions[0],
            sightline_clear_positions[0],
            sightline_block_clear_positions[0],
            support_height_positions[0],
            survival_confirmation_positions[0],
            survival_status_positions[0],
            staging_release_positions[0],
        )
        if not all(left < right for left, right in zip(positions, positions[1:])):
            if positions[2] >= positions[3] or positions[3] >= positions[4]:
                errors.append("Wisp-relative player support must be built and server-confirmed before the live teleport")
            if (
                positions[4] >= positions[5]
                or positions[5] >= positions[6]
                or positions[6] >= positions[7]
            ):
                errors.append(
                    "the full sightline plane must be cleared only after the player is teleported onto and server-confirmed on obsidian support"
                )
            if not positions[7] < positions[8] < positions[9] < positions[10]:
                errors.append("the opaque Wisp sightline block must be cleared and one-block player support height verified before Survival")
            errors.append("Wisp must remain staged through the Survival attack and release only after the accepted hit")

    attack_click_position = status_text.find("WISP_ATTACK_CLICK_DISPATCHED=YES")
    attack_input_status_position = status_text.find("WISP_ATTACK_INPUT_FRAME=YES")
    if not (
        0 <= survival_confirmation_position
        < survival_status_position
        < attack_click_position
        < attack_input_status_position
    ):
        errors.append(
            "fresh server-confirmed Survival transition must precede the real click and its EntityHitResult"
        )

    attack_input_position = log_text.find(attack_input.group(0)) if attack_input else -1
    knockback_set_position = log_text.find(
        "Base value for attribute Knockback Resistance for entity Dev set to 1.0"
    )
    stabilized_position = status_text.find("WISP_CAMERA_KNOCKBACK_RESISTANCE=100_PERCENT_HORIZONTAL")
    attack_target_position = status_text.find("WISP_ATTACK_TARGET_CONFIRMED=YES")
    attack_hurt_status_position = status_text.find("WISP_ATTACK_HURT_ACCEPTED=YES")
    attack_target_set_status_position = status_text.find("WISP_ATTACK_TARGET_SET=YES")
    staging_release_status_position = status_text.find("WISP_CAMERA_STAGING_RELEASE=YES")
    first_zap_capture_position = status_text.find("WISP_ZAP_FRAME_CAPTURE=YES")
    if knockback_set_position < 0 or attack_input_position < 0 or knockback_set_position >= attack_input_position:
        errors.append("player knockback resistance was not established before the real Survival attack")
    if (
        stabilized_position < 0
        or attack_target_position < 0
        or stabilized_position >= attack_target_position
    ):
        errors.append("player stabilization status was not recorded before the real attack target confirmation")
    if (
        stabilized_position < 0
        or first_zap_capture_position < 0
        or stabilized_position > first_zap_capture_position
    ):
        errors.append("player stabilization was not confirmed before FXBolt frame capture")
    if not (
        0 <= attack_target_position
        < attack_hurt_status_position
        < attack_target_set_status_position
        < staging_release_status_position
    ):
        errors.append("smoke staging must release only after client target confirmation, accepted server damage and server target assignment")

    telemetry = _first(
        r"(?m)^WISP_CAMERA_TELEMETRY=PASS id=(\d+) tick=(\d+) playerX=([0-9.+-]+) playerY=([0-9.+-]+) playerZ=([0-9.+-]+) wispX=([0-9.+-]+) wispY=([0-9.+-]+) wispZ=([0-9.+-]+) distance=([0-9.+-]+) aimDot=([0-9.+-]+)$",
        status_text,
    )
    first_frame_id = _first(r"(?m)^WISP_RENDER_FIRST_FRAME_ID=(\d+)$", status_text)
    staging_frozen_logs = list(re.finditer(
        r"(?m)^TC_SMOKE_WISP_STAGING_FROZEN=YES id=(\d+)$", log_text
    ))
    staging_released_logs = list(re.finditer(
        r"(?m)^TC_SMOKE_WISP_STAGING_RELEASED=YES id=(\d+)$", log_text
    ))
    if len(staging_frozen_logs) != 1 or len(staging_released_logs) != 1:
        errors.append("Wisp staging must freeze and release exactly once per real-client attempt")
    else:
        freeze_marker = staging_frozen_logs[0]
        release_marker = staging_released_logs[0]
        if (
            freeze_marker.group(1) != release_marker.group(1)
            or freeze_marker.start() >= release_marker.start()
            or (first_frame_id is not None and freeze_marker.group(1) != first_frame_id.group(1))
        ):
            errors.append("Wisp staging freeze/release must bracket the same rendered Wisp entity")
        if first_frame_id is not None:
            source_id = first_frame_id.group(1)
            hurt_log_position = log_text.find(
                f"TC_SMOKE_WISP_HURT=YES accepted=true source={source_id} attacker="
            )
            target_set_log_position = log_text.find(
                f"TC_SMOKE_WISP_TARGET_SET=YES source={source_id} target="
            )
            if not (
                0 <= attack_input_position
                < hurt_log_position
                < target_set_log_position
                < release_marker.start()
            ):
                errors.append("Wisp staging must release only after the same-ID accepted hit and target assignment")

    first_frame_tick = _first(r"(?m)^WISP_RENDER_FIRST_FRAME_TICK=(\d+)$", status_text)
    pre_attack_track_status = _first(
        r"(?m)^WISP_RENDER_PREATTACK_TRACKING=YES id=(\d+) tick=(\d+) line=(\d+)$",
        status_text,
    )
    capture_tick = _first(r"(?m)^WISP_RENDER_CAPTURE_TICK=(\d+)$", status_text)
    capture_id = _first(r"(?m)^WISP_RENDER_CAPTURE_ID=(\d+)$", status_text)
    first_frame_camera_sample = _first(
        r"(?m)^WISP_RENDER_FIRST_FRAME_CAMERA_SAMPLE=(TC_SMOKE_WISP_CAMERA=YES id=(\d+) aimTarget=render_safe_quarter tick=(\d+) .*? aimDot=([0-9.+-]+)(?: .*)?)$",
        status_text,
    )
    capture_camera = _first(
        r"(?m)^TC_SMOKE_WISP_CAMERA=YES id=(\d+) aimTarget=render_safe_quarter tick=(\d+) "
        r"playerX=([0-9.+-]+) playerY=([0-9.+-]+) playerZ=([0-9.+-]+).*"
        r"wispX=([0-9.+-]+) wispY=([0-9.+-]+) wispZ=([0-9.+-]+).*"
        r"aimDot=([0-9.+-]+)(?: |$)",
        status_text,
    )
    frame_status = _first(
        r"(?m)^WISP_RENDER_FRAME_COMPLETE=YES id=(\d+) tick=(\d+)$",
        status_text,
    )
    first_frame_line_number = _first(
        r"(?m)^WISP_RENDER_FIRST_FRAME_LINE_NUMBER=(\d+)$", status_text
    )
    attack_camera_frame = _first(
        r"(?m)^WISP_ATTACK_CAMERA_FRAME=YES id=(\d+) tick=(\d+) hitType=ENTITY targetId=(\d+) distance=([0-9.+-]+) aimDot=([0-9.+-]+)$",
        status_text,
    )
    attack_camera_complete = _first(
        r"(?m)^WISP_ATTACK_CAMERA_FRAME_COMPLETE=YES id=(\d+) tick=(\d+)$",
        status_text,
    )
    attack_camera_sample = _first(
        r"(?m)^WISP_ATTACK_CAMERA_SAMPLE=(TC_SMOKE_WISP_CAMERA=YES id=(\d+) aimTarget=render_safe_quarter tick=(\d+) .*? aimDot=([0-9.+-]+)(?: .*)?)$",
        status_text,
    )
    attack_camera_reaim = _first(
        r"(?m)^WISP_ATTACK_CAMERA_REAIM=(PREAIMED_NEXT_FRAME|LIVE_ENTITY_FACING)(?: (.+))?$",
        status_text,
    )
    live_reposition_pattern = re.compile(
        r"(?m)^WISP_CAMERA_REPOSITION=LIVE_WISP_MELEE_POSITION .*?Teleported Dev to ([0-9.+-]+), ([0-9.+-]+), ([0-9.+-]+)"
    )
    live_reposition_matches = list(live_reposition_pattern.finditer(status_text))
    prior_live_repositions = [
        match for match in live_reposition_matches
        if attack_camera_reaim is not None and match.start() < attack_camera_reaim.start()
    ]
    live_reposition = prior_live_repositions[-1] if prior_live_repositions else None
    attack_trigger_frame_status = _first(
        r"(?m)^WISP_ATTACKABLE_FRAME=YES id=(\d+) tick=(\d+) hitType=ENTITY targetId=(\d+) position=(PLATFORM|LIVE_WISP) gameTime=(\d+) playerTick=(\d+) distance=([0-9.+-]+) aimDot=([0-9.+-]+)$",
        status_text,
    )
    attackable_frame_status = _first(
        r"(?m)^WISP_ATTACK_INPUT_FRAME=YES id=(\d+) tick=(\d+) hitType=ENTITY targetId=(\d+) gameTime=(\d+) playerTick=(\d+) distance=([0-9.+-]+) aimDot=([0-9.+-]+)$",
        status_text,
    )
    input_correlation_status = _first(
        r"(?m)^WISP_ATTACK_INPUT_FRAME_CORRELATION=PASS source=InputEvent[+]AttackEntityEvent id=(\d+) tick=(\d+) gameTime=(\d+) playerTick=(\d+)$",
        status_text,
    )
    if pre_attack_track is not None and pre_attack_track_status is not None:
        if pre_attack_track.group(1) != pre_attack_track_status.group(1):
            errors.append("pre-attack tracker log and status use different Wisp IDs")
        if pre_attack_track.group(2) != pre_attack_track_status.group(2):
            errors.append("pre-attack tracker log and status use different Wisp ticks")
        log_lines = log_text.splitlines()
        actual_track_line = next(
            (index for index, line in enumerate(log_lines, start=1) if pre_attack_track.group(0) in line),
            None,
        )
        if actual_track_line is None or actual_track_line != int(pre_attack_track_status.group(3)):
            errors.append("pre-attack tracker status does not point to its exact client-log line")
        if first_frame_id is not None and pre_attack_track.group(1) != first_frame_id.group(1):
            errors.append("pre-attack camera tracker and first rendered Wisp use different IDs")
        if first_frame_tick is not None and int(pre_attack_track.group(2)) > int(first_frame_tick.group(1)):
            errors.append("first tracked Wisp tick occurs after the first accepted render frame")
    else:
        errors.append("missing exact pre-attack Wisp camera tracking evidence")

    if frame_status is None:
        errors.append("missing first post-LevelRenderer completed-frame status")
    else:
        if pre_attack_track_status is not None and first_frame_line_number is not None:
            if int(pre_attack_track_status.group(3)) >= int(first_frame_line_number.group(1)):
                errors.append("first completed render frame did not occur after pre-attack camera tracking")
        if first_frame_id is not None and frame_status.group(1) != first_frame_id.group(1):
            errors.append("first completed-frame status and selected first-frame status use different entity IDs")
        if first_frame_tick is not None and frame_status.group(2) != first_frame_tick.group(1):
            errors.append("first completed-frame status and selected first-frame status use different ticks")
        if wisp_rendered and first_frame_id is not None and wisp_rendered.group(1) != first_frame_id.group(1):
            errors.append("first rendered Wisp and selected tracked Wisp use different entity IDs")
    if first_frame_line_number is None:
        errors.append("missing exact first-frame client-log cursor")
    elif frame_status is not None:
        frame_prefix = (
            f"TC_SMOKE_WISP_FRAME_COMPLETE=YES id={frame_status.group(1)} "
            f"tick={frame_status.group(2)} "
        )
        actual_frame_line = next(
            (index for index, line in enumerate(log_text.splitlines(), start=1)
             if line.startswith(frame_prefix)),
            None,
        )
        if actual_frame_line is None or int(first_frame_line_number.group(1)) != actual_frame_line:
            errors.append(
                "first-frame cursor does not point to the exact completed frame: "
                f"expectedLine={actual_frame_line} actualLine={first_frame_line_number.group(1)}"
            )
    if (
        first_frame_id is not None
        and first_frame_tick is not None
        and pre_attack_track_status is not None
        and first_frame_line_number is not None
    ):
        log_lines = log_text.splitlines()
        track_line_number = int(pre_attack_track_status.group(3))
        completed_frame_line_number = int(first_frame_line_number.group(1))
        selected_render_prefix = (
            f"TC_SMOKE_WISP_RENDERED=YES id={first_frame_id.group(1)} "
            f"aspect=aer tick={first_frame_tick.group(1)}"
        )
        selected_render_lines = [
            index
            for index, line in enumerate(log_lines, start=1)
            if track_line_number < index < completed_frame_line_number
            and line.startswith(selected_render_prefix)
        ]
        if len(selected_render_lines) != 1:
            errors.append(
                "selected first tracked frame must have exactly one matching Wisp renderer callback: "
                f"id={first_frame_id.group(1)} tick={first_frame_tick.group(1)} "
                f"found={len(selected_render_lines)}"
            )
        if first_frame_camera_sample is not None:
            if first_frame_camera_sample.group(2, 3) != (
                first_frame_id.group(1),
                first_frame_tick.group(1),
            ):
                errors.append("selected first-frame camera sample does not match the tracked Wisp renderer tick")
    if attack_camera_frame is None:
        errors.append("missing camera frame used for the real Wisp attack")
    if attack_camera_complete is None:
        errors.append("missing completed-frame marker for the real attack camera sample")
    if attack_camera_sample is None:
        errors.append("missing copied live camera sample used for the real attack")
    if attack_camera_reaim is None:
        errors.append("missing provenance for the camera sample used by the real attack")
    if attack_trigger_frame_status is None:
        errors.append("missing status for the AFTER_LEVEL frame that dispatched the real click")
    elif attack_input is not None:
        if attack_trigger_frame_status.group(1) != attack_input.group(1) or attack_trigger_frame_status.group(3) != attack_input.group(1):
            errors.append("click-trigger frame and real input selected different Wisp IDs")
        trigger_pattern = re.compile(
            r"TC_SMOKE_WISP_FRAME_COMPLETE=YES id=(\d+) tick=(\d+) gameTime=(\d+) playerTick=(\d+) "
            r"hitType=ENTITY targetId=(\d+) targetType=thaumcraft:wisp blockPos=none"
        )
        trigger_matches = [
            frame
            for frame in trigger_pattern.finditer(log_text)
            if frame.group(1) == attack_trigger_frame_status.group(1)
            and frame.group(2) == attack_trigger_frame_status.group(2)
            and frame.group(3) == attack_trigger_frame_status.group(5)
            and frame.group(4) == attack_trigger_frame_status.group(6)
            and frame.start() < attack_input.start()
        ]
        if len(trigger_matches) != 1:
            errors.append("click-trigger status does not point to one real same-ID AFTER_LEVEL frame before input")
        elif attackable_frame is not None and trigger_matches[0].start() > attackable_frame.start():
            errors.append("click-trigger frame occurs after the frame correlated with the actual input")
    if input_correlation_status is None:
        errors.append("missing explicit InputEvent/AttackEntityEvent correlation status")
    elif attack_input and client_attack and input_correlation_status.group(1, 2, 3, 4) != (
        attack_input.group(1), client_attack.group(3), attack_input.group(4), attack_input.group(5)
    ):
        errors.append("explicit InputEvent/AttackEntityEvent correlation status does not match the real events")
    if attackable_frame_status is None:
        errors.append("missing status for the actual InputEvent-correlated Wisp camera frame")
    elif input_correlated_frame is None or attackable_frame_status.group(1, 2) != input_correlated_frame.group(1, 2):
        errors.append("input-frame status does not match the completed camera frame correlated to InputEvent")
    elif attackable_frame_status.group(4, 5) != input_correlated_frame.group(3, 4):
        errors.append("input-frame status gameTime/playerTick do not match the InputEvent-correlated frame")
    elif attack_input and (
        attackable_frame_status.group(3) != attack_input.group(1)
        or attackable_frame_status.group(4) != attack_input.group(4)
        or abs(int(attackable_frame_status.group(5)) - int(attack_input.group(5))) > 1
    ):
        errors.append("input-frame status does not match the exact same-ID InputEvent")
    if first_frame_camera_sample is None:
        errors.append("missing camera sample copied from the first completed Wisp frame")
    if attack_camera_frame and attack_camera_complete and attack_camera_sample:
        attack_id, attack_tick = attack_camera_frame.group(1, 2)
        attack_target_id = attack_camera_frame.group(3)
        complete_id, complete_tick = attack_camera_complete.group(1, 2)
        sample_id, sample_tick = attack_camera_sample.group(2, 3)
        attack_distance, attack_aim_dot = map(float, attack_camera_frame.groups()[3:])
        sample_aim_dot = float(attack_camera_sample.group(4))
        if attack_target_id != attack_id:
            errors.append("attack camera status names a different EntityHitResult target")
        if (attack_id, attack_tick) != (complete_id, complete_tick):
            errors.append("attack camera and completed-frame status use different ID/tick")
        if (attack_id, attack_tick) != (sample_id, sample_tick):
            errors.append("attack camera status and copied camera sample use different ID/tick")
        if input_correlated_frame and (attack_id, attack_tick) != (input_correlated_frame.group(1), input_correlated_frame.group(2)):
            errors.append("attack camera sample does not match the completed frame correlated to InputEvent")
        if attackable_frame_status and (attack_id, attack_tick) != attackable_frame_status.group(1, 2):
            errors.append("attack camera status does not match the InputEvent-correlated camera-frame status")
        if client_attack and (attack_id, attack_tick) != (client_attack.group(2), client_attack.group(3)):
            errors.append("attack camera frame and AttackEntityEvent use different target/tick")
        if attack_input and attack_id != attack_input.group(1):
            errors.append("real attack selected a Wisp different from the attack camera sample")
        if wisp_rendered and attack_id != wisp_rendered.group(1):
            errors.append("attack camera sample and rendered Wisp use different entity IDs")
        if abs(attack_aim_dot - sample_aim_dot) > 0.0001:
            errors.append("attack camera status aimDot differs from the copied camera sample")
        attack_position = _first(
            r"playerX=([0-9.+-]+) playerY=([0-9.+-]+) playerZ=([0-9.+-]+).*"
            r"wispX=([0-9.+-]+) wispY=([0-9.+-]+) wispZ=([0-9.+-]+)",
            attack_camera_sample.group(1),
        )
        if attack_position is None:
            errors.append("attack camera sample lacks player/Wisp positions")
        else:
            attack_px, attack_py, attack_pz, attack_wx, attack_wy, attack_wz = map(float, attack_position.groups())
            measured_attack_distance = math.dist(
                (attack_px, attack_py, attack_pz),
                (attack_wx, attack_wy, attack_wz),
            )
            if attack_camera_reaim is not None and attack_camera_reaim.group(1) == "LIVE_ENTITY_FACING":
                if live_reposition is None:
                    errors.append("live-reposition attack sample lacks a parseable server-confirmed teleport position")
                else:
                    reposition_x, reposition_y, reposition_z = map(float, live_reposition.groups())
                    reaim_position = _first(
                        r"Teleported Dev to ([0-9.+-]+), ([0-9.+-]+), ([0-9.+-]+)",
                        attack_camera_reaim.group(2) or "",
                    )
                    if reaim_position is None or any(
                        abs(actual - expected) > 0.05
                        for actual, expected in zip(
                            map(float, reaim_position.groups()),
                            map(float, live_reposition.groups()),
                        )
                    ):
                        errors.append("live-reposition attack re-aim coordinates differ from the server-confirmed teleport")
                    attack_hit_distance = float(attack_input.group(3)) if attack_input is not None else math.inf
                    # The vanilla ray can intersect the Wisp AABB within 3 blocks
                    # even when the entity-origin distance is greater than 3.
                    # Validate the actual hit point, not the earlier staging teleport.
                    if not (
                        attack_distance <= 6.0
                        and abs(attack_distance - measured_attack_distance) <= 0.1
                        and attack_input is not None
                        and 0.0 <= attack_hit_distance <= 3.01
                        and math.isfinite(attack_aim_dot)
                        and -1.0001 <= attack_aim_dot <= 1.0001
                    ):
                        errors.append(
                            "live-reposition attack camera sample is not backed by the exact same-ID in-reach InputEvent and AttackEntityEvent: "
                            f"player=({attack_px:.3f},{attack_py:.3f},{attack_pz:.3f}) "
                            f"distance={attack_distance:.3f} hitDistance={attack_hit_distance:.3f} "
                            f"aimDot={attack_aim_dot:.4f}"
                        )
            elif not (
                12.0 <= attack_px <= 13.0
                and 148.5 <= attack_py <= 149.5
                and 10.0 <= attack_pz <= 11.0
                and attack_distance <= 3.0
                and abs(attack_distance - measured_attack_distance) <= 0.1
                and math.isfinite(attack_aim_dot)
                and -1.0001 <= attack_aim_dot <= 1.0001
            ):
                errors.append(
                    "real attack camera was outside the fixture/melee bounds or had invalid dot telemetry: "
                    f"player=({attack_px:.3f},{attack_py:.3f},{attack_pz:.3f}) "
                    f"distance={attack_distance:.3f} aimDot={attack_aim_dot:.4f}"
                )
        attack_frame_marker = f"TC_SMOKE_WISP_FRAME_COMPLETE=YES id={attack_id} tick={attack_tick}"
        sample_position = log_text.find(attack_camera_sample.group(1))
        completed_position = log_text.find(attack_frame_marker, sample_position + 1) if sample_position >= 0 else -1
        attack_position_in_log = log_text.find(attack_input.group(0)) if attack_input else -1
        if sample_position < 0:
            errors.append("copied attack camera sample does not occur in the client log")
        elif completed_position < sample_position:
            errors.append("attack camera sample has no later matching completed level frame")
        elif attack_position_in_log < completed_position:
            errors.append("real attack input did not occur after its aligned completed camera frame")
        reaim_position = status_text.find(attack_camera_reaim.group(0)) if attack_camera_reaim else -1
        frame_status_position = status_text.find(attack_camera_frame.group(0))
        if reaim_position < 0 or frame_status_position < reaim_position:
            errors.append("attack camera frame was not recorded after its declared camera source")
        if attack_camera_reaim is not None and attack_camera_reaim.group(1) == "PREAIMED_NEXT_FRAME":
            first_frame_status_position = status_text.find("WISP_RENDER_FIRST_FRAME=YES")
            if first_frame_status_position < 0 or reaim_position < first_frame_status_position:
                errors.append("pre-aimed attack camera was not sourced after the first completed Wisp frame")
            if first_frame_camera_sample is not None:
                if attack_camera_sample.group(2) != first_frame_camera_sample.group(2):
                    errors.append("pre-aimed attack sample uses a different Wisp entity")
                if int(attack_camera_sample.group(3)) <= int(first_frame_camera_sample.group(3)):
                    errors.append("pre-aimed attack sample must be later than the first completed Wisp frame")
        elif attack_camera_reaim is not None and status_text.find("WISP_CAMERA_REPOSITION=LIVE_WISP_MELEE_POSITION") < 0:
            errors.append("live-reposition attack sample lacks its server-confirmed player teleport marker")

    if telemetry is None:
        errors.append("missing first-frame camera telemetry")
    else:
        camera_id, camera_tick = telemetry.group(1), telemetry.group(2)
        player_x, player_y, player_z, wisp_x, wisp_y, wisp_z, distance, aim_dot = map(float, telemetry.groups()[2:])
        if first_frame_id is None or first_frame_tick is None:
            errors.append("missing first-frame entity ID/tick status")
        elif (camera_id, camera_tick) != (first_frame_id.group(1), first_frame_tick.group(1)):
            errors.append("first-frame camera telemetry and first-frame status use different ID/tick")
        if capture_id is None or capture_tick is None:
            errors.append("missing attack-input screenshot entity ID/tick")
        elif camera_id != capture_id.group(1):
            errors.append("attack-input screenshot and first-frame camera use different Wisp IDs")
        if capture_camera is None:
            errors.append("missing camera sample copied at attack-input screenshot capture")
        elif capture_id and capture_tick and capture_camera.group(1, 2) != (capture_id.group(1), capture_tick.group(1)):
            errors.append("attack-input screenshot camera sample does not match capture ID/tick")
        if capture_id is not None and capture_tick is not None and attack_camera_frame is not None:
            if (capture_id.group(1), capture_tick.group(1)) != (
                attack_camera_frame.group(1), attack_camera_frame.group(2)
            ):
                errors.append("attack-input aim capture does not reuse the exact attack-input camera frame")
        if capture_camera is not None:
            capture_player_x, capture_player_y, capture_player_z, capture_wisp_x, capture_wisp_y, capture_wisp_z, capture_aim_dot = map(
                float, capture_camera.groups()[2:]
            )
            capture_distance = math.dist(
                (capture_player_x, capture_player_y, capture_player_z),
                (capture_wisp_x, capture_wisp_y, capture_wisp_z),
            )
            if attack_camera_reaim is not None and attack_camera_reaim.group(1) == "LIVE_ENTITY_FACING":
                if live_reposition is None:
                    errors.append("live attack-input camera sample lacks a server-confirmed teleport position")
                else:
                    capture_hit_distance = float(attack_input.group(3)) if attack_input is not None else math.inf
                    # This is the exact ID/tick already tied to the real InputEvent.
                    # A moving Wisp may no longer be at the original staging point.
                    if not (
                        capture_distance <= 6.0
                        and attack_input is not None
                        and 0.0 <= capture_hit_distance <= 3.01
                        and attack_camera_frame is not None
                        and abs(capture_distance - attack_distance) <= 0.1
                        and math.isfinite(capture_aim_dot)
                        and -1.0001 <= capture_aim_dot <= 1.0001
                    ):
                        errors.append(
                            "live attack-input camera sample is not tied to a same-tick camera frame and in-reach InputEvent EntityHitResult: "
                            f"player=({capture_player_x:.3f},{capture_player_y:.3f},{capture_player_z:.3f}) "
                            f"distance={capture_distance:.3f} hitDistance={capture_hit_distance:.3f} "
                            f"aimDot={capture_aim_dot:.4f}"
                        )
            elif not (
                12.0 <= capture_player_x <= 13.0
                and 148.5 <= capture_player_y <= 149.5
                and 10.0 <= capture_player_z <= 11.0
                and capture_distance <= 16.0
                and math.isfinite(capture_aim_dot)
                and -1.0001 <= capture_aim_dot <= 1.0001
            ):
                errors.append(
                    "attack-input camera sample was outside the verified platform/melee bounds: "
                    f"player=({capture_player_x:.3f},{capture_player_y:.3f},{capture_player_z:.3f}) "
                    f"distance={capture_distance:.3f} aimDot={capture_aim_dot:.4f}"
                )
        if capture_id and capture_tick:
            capture_frame = f"TC_SMOKE_WISP_FRAME_COMPLETE=YES id={capture_id.group(1)} tick={capture_tick.group(1)}"
            if capture_frame not in log_text:
                errors.append("attack-input screenshot was not taken after its matching completed level frame")
        if first_frame_camera_sample is not None:
            first_sample_id, first_sample_tick = first_frame_camera_sample.group(2, 3)
            if first_frame_id and first_frame_tick and (first_sample_id, first_sample_tick) != (first_frame_id.group(1), first_frame_tick.group(1)):
                errors.append("copied first-frame camera sample has a different Wisp ID/tick")
            first_sample_line = first_frame_camera_sample.group(1)
            first_sample_position = _first(
                r"playerX=([0-9.+-]+) playerY=([0-9.+-]+) playerZ=([0-9.+-]+).*"
                r"wispX=([0-9.+-]+) wispY=([0-9.+-]+) wispZ=([0-9.+-]+)",
                first_sample_line,
            )
            first_sample_aim = float(first_frame_camera_sample.group(4))
            if first_sample_position is None:
                errors.append("first-frame camera sample lacks player/Wisp positions")
            else:
                fx, fy, fz, wx, wy, wz = map(float, first_sample_position.groups())
                fd = math.dist((fx, fy, fz), (wx, wy, wz))
                if not (12.0 <= fx <= 13.0 and 148.5 <= fy <= 149.5 and 10.0 <= fz <= 11.0 and fd <= 6.0 and first_sample_aim >= 0.99):
                    errors.append("first completed Wisp spawn frame was outside the six-block staging-camera range or not centered on Wisp")
        measured_distance = math.dist((player_x, player_y, player_z), (wisp_x, wisp_y, wisp_z))
        if not (12.0 <= player_x <= 13.0 and 148.5 <= player_y <= 149.5
                and 10.0 <= player_z <= 11.0 and distance <= 6.0
                and abs(distance - measured_distance) <= 0.1 and aim_dot >= 0.99):
            errors.append(
                "first-frame spawn camera is not on the staging platform, within six-block camera range and centered on Wisp: "
                f"player=({player_x:.3f},{player_y:.3f},{player_z:.3f}) "
                f"wisp=({wisp_x:.3f},{wisp_y:.3f},{wisp_z:.3f}) "
                f"distance={distance:.3f} aimDot={aim_dot:.4f}"
            )

    if "Successfully filled 81 block(s)" not in status_text:
        errors.append("fixture platform was not confirmed as the exact 81-block absolute fill")

    aim_marker_count = status_text.count("WISP_AIM_SCREENSHOT_VISIBLE=YES")
    if aim_marker_count < len(AIM_SCREENSHOTS):
        errors.append(
            f"only {aim_marker_count}/{len(AIM_SCREENSHOTS)} crosshair-visibility markers were recorded"
        )

    baseline_marker_count = status_text.count("WISP_BASELINE_SCREENSHOT_CLEAR=YES")
    if baseline_marker_count < len(BASELINE_SCREENSHOTS):
        errors.append(
            f"only {baseline_marker_count}/{len(BASELINE_SCREENSHOTS)} pre-spawn baseline markers were recorded"
        )
    for name in BASELINE_SCREENSHOTS:
        baseline_errors, _, _ = verify_baseline_screenshot(screenshot_dir / name)
        errors.extend(baseline_errors)

    metrics = {}
    for key in ("WISP_ZAP_BASELINE_NOISE", "WISP_ZAP_TRANSIENT_PIXEL_DIFF"):
        match = re.search(rf"(?m)^{key}=([0-9]+)$", status_text)
        if not match:
            errors.append(f"missing numeric screenshot evidence: {key}")
        else:
            metrics[key] = int(match.group(1))
    if len(metrics) == 2:
        required_diff = metrics["WISP_ZAP_BASELINE_NOISE"] * 2 + 8
        if metrics["WISP_ZAP_TRANSIENT_PIXEL_DIFF"] < required_diff:
            errors.append(
                "transient zap pixel delta does not exceed baseline animation noise: "
                f"{metrics['WISP_ZAP_TRANSIENT_PIXEL_DIFF']} < {required_diff}"
            )

    for name in SCREENSHOTS:
        path = screenshot_dir / name
        if not path.is_file() or path.stat().st_size < 128:
            errors.append(f"missing or empty real-client screenshot: {name}")

    for name in AIM_SCREENSHOTS:
        aim_errors, _, _ = verify_aim_screenshot(screenshot_dir / name)
        errors.extend(aim_errors)

    bolt_baseline = screenshot_dir / BOLT_BASELINE_SCREENSHOT
    bolt_frames = (
        (1, screenshot_dir / "80-wisp-zap-frame-a.png"),
        (2, screenshot_dir / "81-wisp-zap-frame-b.png"),
        (3, screenshot_dir / "82-wisp-zap-frame-c.png"),
    )
    bolt_cycle_errors, visible_bolt_frames, _ = verify_bolt_cycle(
        bolt_frames,
        screenshot_dir / "83-wisp-zap-after-expiry.png",
        bolt_baseline,
        roi=BOLT_CAPTURE_ROI,
    )
    errors.extend(bolt_cycle_errors)
    for age, bolt_metrics in visible_bolt_frames:
        print(
            f"WISP_FXBOLT_PIXEL_COMPONENT=YES age={age} "
            f"pixels={bolt_metrics['pixels']:.0f} length={bolt_metrics['length']:.1f} "
            f"width={bolt_metrics['width']:.1f} angleDegrees={bolt_metrics['angle_degrees']:.1f} "
            f"bbox={bolt_metrics['left']:.0f},{bolt_metrics['top']:.0f},"
            f"{bolt_metrics['right']:.0f},{bolt_metrics['bottom']:.0f}"
        )
    if not bolt_cycle_errors:
        print("WISP_FXBOLT_AFTER_EXPIRY=PASS visibleComponents=0")

    for pattern in BAD_LOG_PATTERNS:
        if pattern.search(log_text):
            errors.append(f"client log contains a crash or essentia texture error: {pattern.pattern}")

    return errors


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--aim-only", type=Path, help="verify one crosshair-centered Aer Wisp screenshot")
    parser.add_argument("--baseline-only", type=Path, help="verify one empty pre-Wisp baseline screenshot")
    parser.add_argument("--extract-video-frames-only", action="store_true")
    parser.add_argument("--video-status", type=Path)
    parser.add_argument("--video-file", type=Path)
    parser.add_argument("--video-screenshots", type=Path)
    parser.add_argument("client_log", type=Path, nargs="?")
    parser.add_argument("status_file", type=Path, nargs="?")
    parser.add_argument("screenshots", type=Path, nargs="?")
    args = parser.parse_args()

    if args.aim_only is not None:
        errors, count, bbox = verify_aim_screenshot(args.aim_only)
        if errors:
            for error in errors:
                print(f"WISP_AIM_SCREENSHOT_ERROR: {error}", file=sys.stderr)
            return 1
        print(f"WISP_AIM_SCREENSHOT_VISIBLE=YES pixels={count} bbox={bbox[0]},{bbox[1]},{bbox[2]},{bbox[3]}")
        return 0

    if args.baseline_only is not None:
        errors, count, _ = verify_baseline_screenshot(args.baseline_only)
        if errors:
            for error in errors:
                print(f"WISP_BASELINE_SCREENSHOT_ERROR: {error}", file=sys.stderr)
            return 1
        print(f"WISP_BASELINE_SCREENSHOT_CLEAR=YES pixels={count}")
        return 0

    if args.extract_video_frames_only:
        if args.video_status is None or args.video_file is None or args.video_screenshots is None:
            parser.error("--extract-video-frames-only requires --video-status, --video-file and --video-screenshots")
        errors = extract_video_frames(args.video_status, args.video_file, args.video_screenshots)
        if errors:
            for error in errors:
                print(f"WISP_ZAP_VIDEO_EXTRACTION_ERROR: {error}", file=sys.stderr)
            return 1
        print("WISP_ZAP_VIDEO_FRAMES_EXTRACTED=YES")
        return 0

    if args.client_log is None or args.status_file is None or args.screenshots is None:
        parser.error("client_log, status_file and screenshots are required unless --aim-only is used")

    errors = verify(
        args.client_log.read_text(encoding="utf-8", errors="replace"),
        args.status_file.read_text(encoding="utf-8", errors="replace"),
        args.screenshots,
    )
    if errors:
        for error in errors:
            print(f"WISP_ZAP_CLIENT_EVIDENCE_ERROR: {error}", file=sys.stderr)
        return 1
    print("WISP_FXBOLT_VISUAL_ACCEPTANCE=PASS afterExpiry=clear")
    print("WISP_ZAP_REAL_CLIENT_EVIDENCE_OK")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

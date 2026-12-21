"""Export trained weights for the Bot Train Android app, in full 32-bit floats.

    python export_android.py                                   # weights/bot_head.pt
    python export_android.py --weights runs/bot_head_v3/checkpoints/latest.pt
    python export_android.py --weights weights/bot_head_s.pt --name bot_head_s \
        --cpu-size 288x640 --gpu-size 352x800                     # "Accurate" model

Writes two models into ../bottrain/app/src/main/assets/ (named after --name; bot_head is the
app's "Fast" model, bot_head_s its "Accurate" one):

- bot_head.onnx, input 1x3x224x512, boxes in input pixels: for the app's CPU and AI chip
  (NNAPI) backends, through ONNX Runtime. Wide like a phone screen, so the whole input is game,
  not gray padding.
- bot_head_gpu.tflite, input 1x3x256x576, boxes as fractions of the input: for the GPU backend,
  through LiteRT.

The sizes match the scale the Fast model was trained at (480): on the validation matches it
scores mAP50 0.30-0.32 there and 0.25 at the old 352x800, which shows players half again as big
as it learned them, plus more small false boxes. The smaller input is also about twice as fast.
Far-away enemies get the app's zoom pass. The app reads each model's size from the file.

Nothing is quantized: an 8-bit model was faster but found fewer enemies, so both stay in floats.
After exporting, the TFLite model is checked against ONNX Runtime at the same size on a few
frames: the boxes must agree to within a pixel.

The TFLite export goes through LiteRT's PyTorch converter, which Ultralytics installs the first
time (it also installs its own build of torch).
"""

import argparse
import glob
import shutil
import tempfile
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
ASSETS = HERE.parent / "bottrain" / "app" / "src" / "main" / "assets"
CPU_SIZE = (224, 512)  # height, width
GPU_SIZE = (256, 576)


def letterbox(path, size):
    """A frame letterboxed into size like the app does, as a 1x3xHxW float array."""
    import cv2

    H, W = size
    img = cv2.imread(path)
    h, w = img.shape[:2]
    s = min(W / w, H / h)
    nw, nh = round(w * s), round(h * s)
    out = np.full((H, W, 3), 114, np.uint8)
    px, py = (W - nw) // 2, (H - nh) // 2
    out[py:py + nh, px:px + nw] = cv2.resize(img, (nw, nh), interpolation=cv2.INTER_LINEAR)
    return np.ascontiguousarray(out[:, :, ::-1].transpose(2, 0, 1)[None].astype(np.float32) / 255)


def check(tflite, onnx, frames):
    """Largest box difference in pixels between the two models where either is 25% sure."""
    import onnxruntime as ort
    from ai_edge_litert.interpreter import Interpreter

    it = Interpreter(model_path=str(tflite), num_threads=2)
    it.allocate_tensors()
    i_in, i_out = it.get_input_details()[0]["index"], it.get_output_details()[0]["index"]
    sess = ort.InferenceSession(str(onnx), providers=["CPUExecutionProvider"])
    worst = 0.0
    for f in frames:
        x = letterbox(f, GPU_SIZE)
        a = sess.run(None, {sess.get_inputs()[0].name: x})[0][0]
        it.set_tensor(i_in, x)
        it.invoke()
        b = it.get_tensor(i_out)[0].copy()
        b[[0, 2]] *= GPU_SIZE[1]  # fractions -> pixels, like GpuDetector.kt
        b[[1, 3]] *= GPU_SIZE[0]
        sure = np.maximum(a[4:].max(0), b[4:].max(0)) > 0.25
        if sure.any():
            worst = max(worst, float(np.abs(a[:4, sure] - b[:4, sure]).max()))
    return worst


def main():
    from ultralytics import YOLO

    ap = argparse.ArgumentParser()
    ap.add_argument("--weights", default=str(HERE / "weights" / "bot_head.pt"))
    ap.add_argument("--frames", default=str(HERE / "datasets" / "bot_v2" / "images" / "val" / "*.jpg"),
                    help="frames for the TFLite check")
    ap.add_argument("--name", default="bot_head", help="model file names in the app")
    ap.add_argument("--cpu-size", default=None, help="HxW of the ONNX model, e.g. 224x512")
    ap.add_argument("--gpu-size", default=None, help="HxW of the GPU model, e.g. 256x576")
    args = ap.parse_args()
    global CPU_SIZE, GPU_SIZE
    if args.cpu_size:
        CPU_SIZE = tuple(int(v) for v in args.cpu_size.lower().split("x"))
    if args.gpu_size:
        GPU_SIZE = tuple(int(v) for v in args.gpu_size.lower().split("x"))
    onnx_name = f"{args.name}.onnx"
    tflite_name = f"{args.name}_gpu.tflite"

    ASSETS.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        # Export next to a copy, so the export doesn't drop files beside the original weights.
        w = Path(tmp) / "bot_head.pt"
        shutil.copy(args.weights, w)
        cpu = YOLO(str(w)).export(format="onnx", imgsz=CPU_SIZE, opset=17, simplify=True,
                                  dynamic=False, half=False, device="cpu")
        shutil.copy(cpu, ASSETS / onnx_name)

        gpu = YOLO(str(w)).export(format="tflite", imgsz=GPU_SIZE, half=False, int8=False,
                                  nms=False, device="cpu")
        shutil.copy(gpu, ASSETS / tflite_name)

        # The same weights at the GPU size through ONNX Runtime, as the reference.
        ref_dir = Path(tmp) / "ref"
        ref_dir.mkdir()
        shutil.copy(args.weights, ref_dir / "bot_head.pt")
        ref = YOLO(str(ref_dir / "bot_head.pt")).export(format="onnx", imgsz=GPU_SIZE, opset=17,
                                                       simplify=True, dynamic=False, device="cpu")
        frames = sorted(glob.glob(args.frames))[::50][:8]
        if frames:
            worst = check(ASSETS / tflite_name, ref, frames)
            print(f"TFLite vs ONNX Runtime on {len(frames)} frames: boxes differ by at most {worst:.3f} px")
            if worst > 1.0:
                raise SystemExit("the TFLite model disagrees with ONNX Runtime; not safe to ship")
        else:
            print(f"no frames in {args.frames}: skipped the TFLite check")

    for name in (onnx_name, tflite_name):
        print(f"wrote {ASSETS / name} ({(ASSETS / name).stat().st_size / 1e6:.1f} MB)")


if __name__ == "__main__":
    main()

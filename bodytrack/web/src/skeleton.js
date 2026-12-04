// Body skeleton: MediaPipe's 33 BlazePose landmarks plus 22 anatomical points
// computed from them (spine chain, neck, head top, clavicles, limb midpoints,
// palm and midfoot centres). A pose is a Float32Array of [x, y, z, visibility]
// per point, x and y normalized to the frame.

export const STRIDE = 4;
export const BASE_COUNT = 33;

export const BASE_NAMES = [
  'nose', 'left eye inner', 'left eye', 'left eye outer', 'right eye inner',
  'right eye', 'right eye outer', 'left ear', 'right ear', 'mouth left',
  'mouth right', 'left shoulder', 'right shoulder', 'left elbow', 'right elbow',
  'left wrist', 'right wrist', 'left pinky', 'right pinky', 'left index',
  'right index', 'left thumb', 'right thumb', 'left hip', 'right hip',
  'left knee', 'right knee', 'left ankle', 'right ankle', 'left heel',
  'right heel', 'left foot index', 'right foot index',
];

// Each derived point is an affine combination (weights sum to 1) of earlier
// points, so it moves rigidly with the body and inherits their smoothing.
const DERIVED = [
  ['head center', [[7, 0.5], [8, 0.5]]],
  // Crown sits about two eye-to-mouth distances above the eyes.
  ['head top', [[2, 1.5], [5, 1.5], [9, -1], [10, -1]]],
  ['neck', [[11, 0.5], [12, 0.5]]],
  ['mid neck', [[35, 0.5], [33, 0.5]]],
  ['pelvis', [[23, 0.5], [24, 0.5]]],
  ['lower spine', [[37, 0.75], [35, 0.25]]],
  ['mid spine', [[37, 0.5], [35, 0.5]]],
  ['chest', [[37, 0.25], [35, 0.75]]],
  ['left clavicle', [[35, 0.5], [11, 0.5]]],
  ['right clavicle', [[35, 0.5], [12, 0.5]]],
  ['left upper arm', [[11, 0.5], [13, 0.5]]],
  ['right upper arm', [[12, 0.5], [14, 0.5]]],
  ['left forearm', [[13, 0.5], [15, 0.5]]],
  ['right forearm', [[14, 0.5], [16, 0.5]]],
  ['left palm', [[15, 1 / 3], [17, 1 / 3], [19, 1 / 3]]],
  ['right palm', [[16, 1 / 3], [18, 1 / 3], [20, 1 / 3]]],
  ['left thigh', [[23, 0.5], [25, 0.5]]],
  ['right thigh', [[24, 0.5], [26, 0.5]]],
  ['left shin', [[25, 0.5], [27, 0.5]]],
  ['right shin', [[26, 0.5], [28, 0.5]]],
  ['left midfoot', [[29, 0.5], [31, 0.5]]],
  ['right midfoot', [[30, 0.5], [32, 0.5]]],
];

export const DERIVED_COUNT = DERIVED.length;
export const TOTAL_COUNT = BASE_COUNT + DERIVED_COUNT;
export const POINT_NAMES = [...BASE_NAMES, ...DERIVED.map(([name]) => name)];

// 0 = centre line, 1 = person's left, 2 = person's right.
export const SIDE = new Uint8Array(TOTAL_COUNT).map((_, i) => {
  const name = POINT_NAMES[i];
  if (name.startsWith('left') || name === 'mouth left') return 1;
  if (name.startsWith('right') || name === 'mouth right') return 2;
  return 0;
});

// The same connections MediaPipe draws.
export const BASE_CONNECTIONS = [
  [0, 1], [1, 2], [2, 3], [3, 7], [0, 4], [4, 5], [5, 6], [6, 8], [9, 10],
  [11, 12], [11, 13], [13, 15], [15, 17], [15, 19], [15, 21], [17, 19],
  [12, 14], [14, 16], [16, 18], [16, 20], [16, 22], [18, 20], [11, 23],
  [12, 24], [23, 24], [23, 25], [24, 26], [25, 27], [26, 28], [27, 29],
  [28, 30], [29, 31], [30, 32], [27, 31], [28, 32],
];

// Full skeleton routed through the derived points.
export const FULL_CONNECTIONS = [
  // face
  [0, 1], [1, 2], [2, 3], [3, 7], [0, 4], [4, 5], [5, 6], [6, 8], [9, 10],
  // head and spine
  [34, 33], [33, 36], [36, 35], [35, 40], [40, 39], [39, 38], [38, 37],
  // shoulder girdle
  [35, 41], [41, 11], [35, 42], [42, 12],
  // left arm and hand
  [11, 43], [43, 13], [13, 45], [45, 15], [15, 47], [15, 17], [15, 19],
  [15, 21], [17, 19],
  // right arm and hand
  [12, 44], [44, 14], [14, 46], [46, 16], [16, 48], [16, 18], [16, 20],
  [16, 22], [18, 20],
  // torso outline and hips
  [11, 23], [12, 24], [23, 37], [37, 24],
  // left leg and foot
  [23, 49], [49, 25], [25, 51], [51, 27], [27, 29], [29, 53], [53, 31],
  [27, 31],
  // right leg and foot
  [24, 50], [50, 26], [26, 52], [52, 28], [28, 30], [30, 54], [54, 32],
  [28, 32],
];

/**
 * Adds the derived points to a base pose.
 * @param {Float32Array} base BASE_COUNT * STRIDE values
 * @param {Float32Array} [out] TOTAL_COUNT * STRIDE values to fill
 */
export function expandPose(base, out = new Float32Array(TOTAL_COUNT * STRIDE)) {
  out.set(base.subarray(0, BASE_COUNT * STRIDE));
  for (let d = 0; d < DERIVED_COUNT; d++) {
    const parts = DERIVED[d][1];
    let x = 0, y = 0, z = 0, vis = 1;
    for (const [index, weight] of parts) {
      const o = index * STRIDE;
      x += out[o] * weight;
      y += out[o + 1] * weight;
      z += out[o + 2] * weight;
      vis = Math.min(vis, out[o + 3]);
    }
    const o = (BASE_COUNT + d) * STRIDE;
    out[o] = x;
    out[o + 1] = y;
    out[o + 2] = z;
    out[o + 3] = vis;
  }
  return out;
}

// Pose of the person in demo-body.webp (normalized to the image).
const DEMO = [
  [0.50095, 0.11984, 1], [0.50509, 0.10217, 1], [0.50771, 0.10292, 1],
  [0.51074, 0.10382, 1], [0.4948, 0.10112, 1], [0.49014, 0.10104, 1],
  [0.48571, 0.10115, 1], [0.5127, 0.11349, 0.9999], [0.47817, 0.10891, 1],
  [0.50643, 0.1359, 1], [0.49255, 0.13415, 1], [0.54018, 0.21672, 1],
  [0.44229, 0.21525, 1], [0.58328, 0.3264, 0.9929], [0.39428, 0.31896, 0.9954],
  [0.60202, 0.21392, 0.9946], [0.38891, 0.20728, 0.9973],
  [0.60421, 0.18748, 0.9856], [0.38669, 0.17678, 0.9933],
  [0.59981, 0.17574, 0.9848], [0.3906, 0.16559, 0.9927],
  [0.5977, 0.18647, 0.9792], [0.39298, 0.17574, 0.9877],
  [0.52179, 0.46485, 0.9997], [0.46283, 0.46831, 0.9996],
  [0.53912, 0.68335, 0.9845], [0.44552, 0.68385, 0.9842],
  [0.55007, 0.87106, 0.9787], [0.43368, 0.86889, 0.9827],
  [0.54512, 0.896, 0.8686], [0.43844, 0.89616, 0.8653],
  [0.5654, 0.92406, 0.9673], [0.41886, 0.92597, 0.971],
];

export const DEMO_POSE = new Float32Array(BASE_COUNT * STRIDE);
DEMO.forEach(([x, y, vis], i) => DEMO_POSE.set([x, y, 0, vis], i * STRIDE));

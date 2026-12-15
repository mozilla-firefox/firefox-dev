"use strict";

const OUTPUT_DECL = ty => `
struct Output {
  @size(${ty === "f16" ? 8 : 16}) value : mat2x2<${ty}>
};
@group(0) @binding(0) var<storage, read_write> outputs : array<Output, 1>;
`;

const VARIANTS = {
  a_baseline: `enable f16;
${OUTPUT_DECL("f16")}
const values = array(
  mat2x2<f16>(mat2x2(11.0h, 12.0h, 21.0h, 22.0h))
);

@compute @workgroup_size(1)
fn main() {
  for (var i = 0u; i < 1; i++) {
    outputs[i].value = values[i];
  }
}`,
  b_const_index: `enable f16;
${OUTPUT_DECL("f16")}
const values = array(
  mat2x2<f16>(mat2x2(11.0h, 12.0h, 21.0h, 22.0h))
);

@compute @workgroup_size(1)
fn main() {
  outputs[0].value = values[0];
}`,
  c_no_array: `enable f16;
${OUTPUT_DECL("f16")}
const value = mat2x2<f16>(mat2x2(11.0h, 12.0h, 21.0h, 22.0h));

@compute @workgroup_size(1)
fn main() {
  for (var i = 0u; i < 1; i++) {
    outputs[i].value = value;
  }
}`,
  d_private_var: `enable f16;
${OUTPUT_DECL("f16")}
var<private> values = array(
  mat2x2<f16>(mat2x2(11.0h, 12.0h, 21.0h, 22.0h))
);

@compute @workgroup_size(1)
fn main() {
  for (var i = 0u; i < 1; i++) {
    outputs[i].value = values[i];
  }
}`,
  e_per_column: `enable f16;
${OUTPUT_DECL("f16")}
const values = array(
  mat2x2<f16>(mat2x2(11.0h, 12.0h, 21.0h, 22.0h))
);

@compute @workgroup_size(1)
fn main() {
  for (var i = 0u; i < 1; i++) {
    outputs[i].value[0] = values[i][0];
    outputs[i].value[1] = values[i][1];
  }
}`,
  g_let_binding: `enable f16;
${OUTPUT_DECL("f16")}
const values = array(
  mat2x2<f16>(mat2x2(11.0h, 12.0h, 21.0h, 22.0h))
);

@compute @workgroup_size(1)
fn main() {
  for (var i = 0u; i < 1; i++) {
    let m = values[i];
    outputs[i].value = m;
  }
}`,
  f_f32_control: `
${OUTPUT_DECL("f32")}
const values = array(
  mat2x2<f32>(mat2x2(11.0, 12.0, 21.0, 22.0))
);

@compute @workgroup_size(1)
fn main() {
  for (var i = 0u; i < 1; i++) {
    outputs[i].value = values[i];
  }
}`,
};

async function runProbe(name) {
  SimpleTest.requestLongerTimeout(4);
  const adapter = await navigator.gpu.requestAdapter();
  ok(adapter, "got adapter");
  const needsF16 = !name.startsWith("f_");
  if (needsF16 && !adapter.features.has("shader-f16")) {
    todo(false, `[bug2011943] ${name}: adapter lacks shader-f16, skipping`);
    return;
  }
  const device = await adapter.requestDevice({
    requiredFeatures: needsF16 ? ["shader-f16"] : [],
  });
  const code = VARIANTS[name];
  info(`[bug2011943] ${name} WGSL:\n${code}`);
  device.pushErrorScope("validation");
  device.pushErrorScope("internal");
  const module = device.createShaderModule({ code });
  const t0 = performance.now();
  let error = null;
  try {
    await device.createComputePipelineAsync({
      layout: "auto",
      compute: { module, entryPoint: "main" },
    });
  } catch (e) {
    error = e;
  }
  const elapsed = performance.now() - t0;
  const internal = await device.popErrorScope();
  const validation = await device.popErrorScope();
  const message = error
    ? `${error.name}: ${error.message}`
    : (internal ?? validation)?.message;
  ok(
    !message,
    `[bug2011943] ${name}: ${elapsed.toFixed(0)} ms; ${message ?? "no error"}`
  );
  device.destroy();
}

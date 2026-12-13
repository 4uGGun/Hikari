#include <arm_neon.h>
#include <cstddef>
#include <cstdint>

// Same single-row ABI as ggml-cpu/vec.h. Baseline AArch64 supports widening
// half weights to float without requiring the optional FP16 arithmetic extension.
extern "C" void __wrap_ggml_vec_dot_f16_f32(int n, float *out, size_t, const uint16_t *x,
                                           size_t, const float *y, size_t, int) {
    float32x4_t a = vdupq_n_f32(0), b = a, c = a, d = a;
    int i = 0;
    for (; i + 16 <= n; i += 16) {
        const auto lo = vreinterpretq_f16_u16(vld1q_u16(x + i));
        const auto hi = vreinterpretq_f16_u16(vld1q_u16(x + i + 8));
        a = vfmaq_f32(a, vcvt_f32_f16(vget_low_f16(lo)), vld1q_f32(y + i));
        b = vfmaq_f32(b, vcvt_high_f32_f16(lo), vld1q_f32(y + i + 4));
        c = vfmaq_f32(c, vcvt_f32_f16(vget_low_f16(hi)), vld1q_f32(y + i + 8));
        d = vfmaq_f32(d, vcvt_high_f32_f16(hi), vld1q_f32(y + i + 12));
    }
    float sum = vaddvq_f32(vaddq_f32(vaddq_f32(a, b), vaddq_f32(c, d)));
    for (; i < n; ++i) {
        __fp16 weight;
        __builtin_memcpy(&weight, x + i, sizeof(weight));
        sum += static_cast<float>(weight) * y[i];
    }
    *out = sum;
}

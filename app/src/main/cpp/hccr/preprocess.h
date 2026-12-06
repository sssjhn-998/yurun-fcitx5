/*
 * HCCR 预处理 —— 来自 Ismantic/Handwritten (Apache-2.0)
 *
 * 算法（与 CASIA HWDB1.1 MobileNetV2 训练口径完全一致）：
 *   1. 输入灰度图 (uint8, 255=白底, 0=黑笔画)
 *   2. 找前景 bbox (像素 < 220)
 *   3. 裁切 bbox，长边等比缩到 56，separable 三角核 bilinear (等价 PIL.Image.BILINEAR)
 *   4. 居中放到 64x64 白底
 *   5. 翻转 + 归一化 -> float[64*64] (0=背景, 1=笔画)
 */

#ifndef HCCR_PREPROCESS_H
#define HCCR_PREPROCESS_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define HCCR_CANVAS_SIZE  64
#define HCCR_CONTENT_SIZE 56
#define HCCR_FG_THRESHOLD 220

int hccr_preprocess(const uint8_t* gray, int w, int h, float* out);

#ifdef __cplusplus
}
#endif

#endif /* HCCR_PREPROCESS_H */

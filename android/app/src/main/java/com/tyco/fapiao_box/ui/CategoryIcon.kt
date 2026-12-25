package com.tyco.fapiao_box.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tyco.fapiao_box.model.ExpenseCategory

/** 简约线性费用类别图标（Canvas 自绘，避免引入庞大的扩展图标库，也替代旧版 emoji）。 */
@Composable
fun CategoryIcon(
    category: ExpenseCategory,
    modifier: Modifier = Modifier,
    tint: Color = Color(category.color)
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val strokeWidth = size.minDimension * 0.085f
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(tint, Offset(w * x1, h * y1), Offset(w * x2, h * y2), strokeWidth, StrokeCap.Round)
        fun circle(cx: Float, cy: Float, r: Float) =
            drawCircle(tint, radius = w * r, center = Offset(w * cx, h * cy), style = stroke)
        fun path(block: Path.() -> Unit) {
            val p = Path().apply { block() }
            drawPath(p, tint, style = stroke)
        }

        when (category) {
            ExpenseCategory.ticket -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.08f, h * 0.24f),
                    size = Size(w * 0.84f, h * 0.52f),
                    cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
                    style = stroke
                )
                line(0.64f, 0.30f, 0.64f, 0.70f)
                line(0.36f, 0.44f, 0.36f, 0.56f)
            }
            ExpenseCategory.flight -> {
                path {
                    moveTo(w * 0.12f, h * 0.52f)
                    lineTo(w * 0.88f, h * 0.15f)
                    lineTo(w * 0.58f, h * 0.86f)
                    lineTo(w * 0.46f, h * 0.57f)
                    close()
                }
                line(0.46f, 0.57f, 0.88f, 0.15f)
            }
            ExpenseCategory.refundFee -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.08f, h * 0.24f),
                    size = Size(w * 0.84f, h * 0.52f),
                    cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
                    style = stroke
                )
                line(0.34f, 0.50f, 0.70f, 0.50f)
                path {
                    moveTo(w * 0.44f, h * 0.38f)
                    lineTo(w * 0.33f, h * 0.50f)
                    lineTo(w * 0.44f, h * 0.62f)
                }
            }
            ExpenseCategory.luggage -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.20f, h * 0.30f),
                    size = Size(w * 0.60f, h * 0.52f),
                    cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
                    style = stroke
                )
                path {
                    moveTo(w * 0.38f, h * 0.30f)
                    lineTo(w * 0.38f, h * 0.14f)
                    lineTo(w * 0.62f, h * 0.14f)
                    lineTo(w * 0.62f, h * 0.30f)
                }
                line(0.36f, 0.44f, 0.36f, 0.70f)
                line(0.64f, 0.44f, 0.64f, 0.70f)
                circle(0.32f, 0.88f, 0.045f)
                circle(0.68f, 0.88f, 0.045f)
            }
            ExpenseCategory.taxi -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.09f, h * 0.53f),
                    size = Size(w * 0.82f, h * 0.23f),
                    cornerRadius = CornerRadius(w * 0.08f, w * 0.08f),
                    style = stroke
                )
                path {
                    moveTo(w * 0.25f, h * 0.53f)
                    lineTo(w * 0.36f, h * 0.32f)
                    lineTo(w * 0.64f, h * 0.32f)
                    lineTo(w * 0.75f, h * 0.53f)
                }
                circle(0.31f, 0.76f, 0.075f)
                circle(0.69f, 0.76f, 0.075f)
                line(0.40f, 0.26f, 0.60f, 0.26f)
            }
            ExpenseCategory.courier -> {
                path {
                    moveTo(w * 0.50f, h * 0.10f)
                    lineTo(w * 0.88f, h * 0.30f)
                    lineTo(w * 0.50f, h * 0.50f)
                    lineTo(w * 0.12f, h * 0.30f)
                    close()
                }
                line(0.12f, 0.30f, 0.12f, 0.70f)
                line(0.88f, 0.30f, 0.88f, 0.70f)
                line(0.50f, 0.50f, 0.50f, 0.90f)
                path {
                    moveTo(w * 0.12f, h * 0.70f)
                    lineTo(w * 0.50f, h * 0.90f)
                    lineTo(w * 0.88f, h * 0.70f)
                }
            }
            ExpenseCategory.hotel -> {
                line(0.10f, 0.74f, 0.90f, 0.74f)
                line(0.14f, 0.36f, 0.14f, 0.74f)
                line(0.14f, 0.54f, 0.88f, 0.54f)
                circle(0.29f, 0.46f, 0.075f)
                line(0.22f, 0.74f, 0.22f, 0.80f)
                line(0.78f, 0.74f, 0.78f, 0.80f)
            }
            ExpenseCategory.allowance -> {
                circle(0.50f, 0.50f, 0.37f)
                line(0.38f, 0.33f, 0.50f, 0.50f)
                line(0.62f, 0.33f, 0.50f, 0.50f)
                line(0.50f, 0.50f, 0.50f, 0.70f)
                line(0.39f, 0.54f, 0.61f, 0.54f)
                line(0.39f, 0.63f, 0.61f, 0.63f)
            }
            ExpenseCategory.food -> {
                line(0.30f, 0.14f, 0.30f, 0.52f)
                line(0.22f, 0.14f, 0.22f, 0.34f)
                line(0.38f, 0.14f, 0.38f, 0.34f)
                path {
                    moveTo(w * 0.22f, h * 0.34f)
                    quadraticTo(w * 0.30f, h * 0.42f, w * 0.38f, h * 0.34f)
                }
                line(0.30f, 0.52f, 0.30f, 0.86f)
                path {
                    moveTo(w * 0.68f, h * 0.14f)
                    quadraticTo(w * 0.80f, h * 0.22f, w * 0.78f, h * 0.52f)
                    lineTo(w * 0.68f, h * 0.52f)
                    close()
                }
                line(0.71f, 0.52f, 0.71f, 0.86f)
            }
            ExpenseCategory.purchase -> {
                path {
                    moveTo(w * 0.20f, h * 0.36f)
                    lineTo(w * 0.80f, h * 0.36f)
                    lineTo(w * 0.73f, h * 0.86f)
                    lineTo(w * 0.27f, h * 0.86f)
                    close()
                }
                path {
                    moveTo(w * 0.34f, h * 0.36f)
                    quadraticTo(w * 0.50f, h * 0.12f, w * 0.66f, h * 0.36f)
                }
                line(0.38f, 0.52f, 0.62f, 0.52f)
            }
            ExpenseCategory.other -> {
                path {
                    moveTo(w * 0.25f, h * 0.14f)
                    lineTo(w * 0.75f, h * 0.14f)
                    lineTo(w * 0.75f, h * 0.86f)
                    lineTo(w * 0.65f, h * 0.78f)
                    lineTo(w * 0.55f, h * 0.86f)
                    lineTo(w * 0.45f, h * 0.78f)
                    lineTo(w * 0.35f, h * 0.86f)
                    lineTo(w * 0.25f, h * 0.78f)
                    close()
                }
                line(0.37f, 0.36f, 0.63f, 0.36f)
                line(0.37f, 0.50f, 0.63f, 0.50f)
                line(0.37f, 0.64f, 0.55f, 0.64f)
            }
        }
    }
}

@Composable
fun CategoryIconBadge(category: ExpenseCategory, size: Dp = 42.dp, modifier: Modifier = Modifier) {
    val color = Color(category.color)
    Surface(
        shape = RoundedCornerShape(size / 3f),
        color = color.copy(alpha = 0.12f),
        modifier = modifier.size(size)
    ) {
        Box(contentAlignment = Alignment.Center) {
            CategoryIcon(category, Modifier.size(size * 0.54f))
        }
    }
}
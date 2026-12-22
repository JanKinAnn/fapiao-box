package com.tyco.fapiao_box.service

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.tyco.fapiao_box.model.ParsedInvoice
import com.tyco.fapiao_box.model.PaymentVoucherInfo
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 拍照/图片 OCR 识别（ML Kit 中文）。 */
class OcrService(private val pdf: PdfService) {

    private fun recognizeResult(bitmap: Bitmap): Text {
        val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        return try {
            Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), 30, TimeUnit.SECONDS)
        } finally {
            recognizer.close()
        }
    }

    private fun decode(path: String, maxDim: Int = 2600): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        var sample = 1
        while (max(opts.outWidth, opts.outHeight) / sample > maxDim) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    fun recognizeInvoice(imagePath: String): ParsedInvoice {
        val bmp = decode(imagePath) ?: return ParsedInvoice()
        try {
            val text = recognizeResult(bmp).text
            return InvoiceParser.parsePaperReceipt(text)
        } finally { bmp.recycle() }
    }

    fun recognizePaymentVoucher(imagePath: String): PaymentVoucherInfo {
        val bmp = decode(imagePath) ?: return PaymentVoucherInfo()
        try {
            val recognized = recognizeResult(bmp)
            val parsed = InvoiceParser.parsePaymentVoucher(recognized.text)
            val positioned = paymentNumberFromLayout(recognized) ?: return parsed
            return PaymentVoucherInfo(no = positioned.second, noLabel = positioned.first, amount = parsed.amount, date = parsed.date)
        } finally { bmp.recycle() }
    }

    fun recognizePdfInvoice(pdfPath: String): ParsedInvoice {
        val bmp = pdf.renderPagePng(pdfPath) ?: throw IllegalStateException("PDF 页面渲染失败")
        try {
            return InvoiceParser.parseEInvoice(recognizeResult(bmp).text)
        } finally { bmp.recycle() }
    }

    private fun paymentNumberFromLayout(recognized: Text): Pair<String, String>? {
        val lines = mutableListOf<Text.Line>()
        for (b in recognized.textBlocks) lines.addAll(b.lines)
        val labels = listOf(
            "交易单号" to Regex("""^交易\s*单号${'$'}"""),
            "转账单号" to Regex("""^转账\s*单号${'$'}"""),
            "商户单号" to Regex("""^商[户戶]\s*单号${'$'}"""),
            "流水号" to Regex("""^流水\s*号${'$'}"""),
            "订单号" to Regex("""^订单\s*号${'$'}"""),
            "单号" to Regex("""^单号${'$'}""")
        )
        val numberPattern = Regex("""[A-Za-z0-9\-]{8,64}""")
        for ((label, pattern) in labels) {
            for (labelLine in lines) {
                val labelText = labelLine.text.replace(Regex("""\s+"""), "")
                if (!pattern.matches(labelText)) continue
                val labelBox = labelLine.boundingBox ?: continue
                var bestNumber: String? = null
                var bestScore: Double? = null
                for (candidate in lines) {
                    if (candidate === labelLine) continue
                    val matches = numberPattern.findAll(candidate.text.replace(Regex("""\s+"""), "")).toList()
                    if (matches.isEmpty()) continue
                    val box = candidate.boundingBox ?: continue
                    val labelCenterY = labelBox.top + labelBox.height() / 2.0
                    val candCenterY = box.top + box.height() / 2.0
                    val verticalDistance = abs(candCenterY - labelCenterY)
                    val tolerance = max(labelBox.height(), box.height()) * 1.5
                    if (verticalDistance > tolerance) continue
                    if (box.left < labelBox.right - 12) continue
                    val horizontalDistance = box.left - labelBox.right
                    val score = verticalDistance * 4 + abs(horizontalDistance)
                    if (bestScore == null || score < bestScore) {
                        bestNumber = matches.first().value
                        bestScore = score
                    }
                }
                if (bestNumber != null) return label to bestNumber
            }
        }
        return null
    }
}
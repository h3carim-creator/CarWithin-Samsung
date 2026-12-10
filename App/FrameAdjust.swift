import Foundation
import CoreImage

/// 春风圆屏仪表（450CL-C）的画面调节：四边边距、缩放、位移。
/// 与 Android 版 InstrumentOutput.drawCropped 使用完全相同的语义，保证两端所见即所得：
///   ① 黑底；② 画面按四边边距内缩得到安全区；③ 源画面按安全区宽高比等比居中裁切（不变形）；
///   ④ 以安全区中心为锚点按 zoom 缩放显示矩形；⑤ 叠加 offset 位移；超出画布部分被裁掉。
struct FrameAdjust: Equatable, Codable {
    var marginLeft: Int = 0
    var marginTop: Int = 0
    var marginRight: Int = 0
    var marginBottom: Int = 0
    /// 50…200，100 = 恰好填满安全区。
    var zoom: Int = 100
    /// -100…100，相对安全区宽/高的百分比；正值 = 画面右/下移。
    var offsetX: Int = 0
    var offsetY: Int = 0

    static let `default` = FrameAdjust()

    private static let storeKey = "frameAdjust-450CLC"

    static func load() -> FrameAdjust {
        guard let data = UserDefaults.standard.data(forKey: storeKey),
              let value = try? JSONDecoder().decode(FrameAdjust.self, from: data) else { return .default }
        return value.clamped
    }

    func save() {
        guard let data = try? JSONEncoder().encode(clamped) else { return }
        UserDefaults.standard.set(data, forKey: Self.storeKey)
    }

    var clamped: FrameAdjust {
        var v = self
        v.marginLeft = min(max(v.marginLeft, 0), 240)
        v.marginTop = min(max(v.marginTop, 0), 240)
        v.marginRight = min(max(v.marginRight, 0), 240)
        v.marginBottom = min(max(v.marginBottom, 0), 240)
        v.zoom = min(max(v.zoom, 50), 200)
        v.offsetX = min(max(v.offsetX, -100), 100)
        v.offsetY = min(max(v.offsetY, -100), 100)
        return v
    }

    var isDefault: Bool { self == .default }

    /// 把 CarPlay 源画面按边距/缩放/位移合成到给定画布（黑底 + 变换后画面）。
    /// 算法逐行对应 Android InstrumentOutput.drawCropped，两端结果一致。
    func render(_ source: CIImage, into buffer: CVPixelBuffer, width: Int, height: Int, compositor: CIContext) {
        let w = CGFloat(width), h = CGFloat(height)
        let v = clamped
        let dstL = max(CGFloat(v.marginLeft), 0)
        let dstT = max(CGFloat(v.marginTop), 0)
        let dstR = max(w - CGFloat(v.marginRight), dstL + 1)
        let dstB = max(h - CGFloat(v.marginBottom), dstT + 1)
        let dstW = dstR - dstL, dstH = dstB - dstT

        // 源画面按安全区宽高比等比居中裁切（cover，不变形）。
        let src = source.extent
        let srcAspect = src.width / src.height
        let dstAspect = dstW / dstH
        let crop: CGRect
        if srcAspect > dstAspect {
            let ch = src.height, cw = ch * dstAspect
            crop = CGRect(x: src.midX - cw / 2, y: src.minY, width: cw, height: ch)
        } else {
            let cw = src.width, ch = cw / dstAspect
            crop = CGRect(x: src.minX, y: src.midY - ch / 2, width: cw, height: ch)
        }

        // 安全区中心为锚点，按缩放扩展/收缩显示矩形，再叠加位移。
        // 位移 -100…100 = 相对安全区宽/高的百分比；正值右/下。
        let scale = CGFloat(v.zoom) / 100
        let cx = (dstL + dstR) / 2 + CGFloat(v.offsetX) / 100 * dstW
        // CoreImage 原点在左下，Android 原点在左上：上下位移取反以保持「正值下移」语义。
        let cy = h - ((dstT + dstB) / 2 + CGFloat(v.offsetY) / 100 * dstH)
        let halfW = dstW * scale / 2, halfH = dstH * scale / 2
        let target = CGRect(x: cx - halfW, y: cy - halfH, width: halfW * 2, height: halfH * 2)

        let cropped = source.cropped(to: crop)
        let sx = target.width / crop.width, sy = target.height / crop.height
        // 目标变换 M = T(target.min) · S(sx,sy) · T(-crop.min)，
        // 使 crop 区域的四角恰好映射到 target 区域（concatenating 为右乘，故顺序如此）。
        var transform = CGAffineTransform(translationX: target.minX, y: target.minY)
        transform = transform.concatenating(CGAffineTransform(scaleX: sx, y: sy))
        transform = transform.concatenating(CGAffineTransform(translationX: -crop.minX, y: -crop.minY))
        let placed = cropped.transformed(by: transform)

        let bounds = CGRect(x: 0, y: 0, width: w, height: h)
        compositor.render(placed.composited(over: CIImage(color: .black)).cropped(to: bounds),
                          to: buffer, bounds: bounds, colorSpace: CGColorSpaceCreateDeviceRGB())
    }
}

package com.dnt.hyperos4viethoa.data

data class BloatwareItem(
    val packageName: String,
    val title: String,
    val category: String,
    val safetyLevel: String, // "Rất an toàn" | "Cân nhắc"
    val description: String,
    var isInstalled: Boolean = false,
    var isSelected: Boolean = false
)

object BloatwareCatalog {
    fun getCatalog(): List<BloatwareItem> = listOf(
        // Quảng cáo & Theo dõi
        BloatwareItem("com.miui.msa.global", "MSA (Quảng cáo hệ thống)", "Quảng cáo", "Rất an toàn", "Dịch vụ hiển thị quảng cáo trong app Xiaomi"),
        BloatwareItem("com.miui.systemAdSolution", "System Ad Solution", "Quảng cáo", "Rất an toàn", "Dịch vụ quảng cáo hệ thống ROM China"),
        BloatwareItem("com.miui.analytics", "MIUI Analytics", "Quảng cáo", "Rất an toàn", "Thu thập dữ liệu chẩn đoán & quảng cáo"),
        BloatwareItem("com.xiaomi.ab", "Xiaomi AB Testing", "Quảng cáo", "Rất an toàn", "Thử nghiệm tính năng & gợi ý quảng cáo"),
        BloatwareItem("com.xiaomi.joyose", "Joyose (Quảng cáo / Cloud)", "Quảng cáo", "Cân nhắc", "Liên quan lịch & điều tiết game; chỉ gỡ nếu muốn tắt giới hạn cloud"),

        // Trợ lý XiaoAI & Dịch vụ nội địa Trung Quốc
        BloatwareItem("com.miui.voiceassist", "XiaoAI (Tiểu Ái Đồng Học)", "Nội địa TQ", "Rất an toàn", "Trợ lý giọng nói tiếng Trung không dùng ở VN"),
        BloatwareItem("com.xiaomi.aicr", "Xiaomi AI Content Recognition", "Nội địa TQ", "Rất an toàn", "Nhận diện nội dung AI tiếng Trung"),
        BloatwareItem("com.miui.hybrid", "Quick Apps (Ứng dụng nhanh)", "Nội địa TQ", "Rất an toàn", "Mở link bằng ứng dụng nhanh tiếng Trung"),
        BloatwareItem("com.miui.hybrid.accessory", "Quick Apps Accessory", "Nội địa TQ", "Rất an toàn", "Thành phần phụ trợ của Quick Apps"),
        BloatwareItem("com.miui.yellowpage", "Trang vàng (Yellow Pages)", "Nội địa TQ", "Rất an toàn", "Danh bạ dịch vụ doanh nghiệp Trung Quốc"),
        BloatwareItem("com.miui.personalassistant", "Kho ứng dụng màn hình -1", "Nội địa TQ", "Cân nhắc", "Màn hình vuốt trái chứa thẻ tin tức tiếng Trung"),
        BloatwareItem("com.miui.contentextension", "Truyền tải nội dung (Taplus)", "Nội địa TQ", "Rất an toàn", "Nhấn giữ tách chữ tiếng Trung"),
        BloatwareItem("com.xiaomi.market", "GetApps (Kho app Trung Quốc)", "Nội địa TQ", "Cân nhắc", "Kho ứng dụng nội địa TQ; chỉ gỡ khi đã có CH Play"),
        BloatwareItem("com.xiaomi.gamecenter", "Mi Game Center", "Nội địa TQ", "Rất an toàn", "Trung tâm trò chơi nội địa Trung Quốc"),
        BloatwareItem("com.xiaomi.gamecenter.sdk.service", "Game Center SDK", "Nội địa TQ", "Rất an toàn", "Dịch vụ nền cho Mi Game Center"),
        BloatwareItem("com.miui.newmidrive", "Mi Drive", "Nội địa TQ", "Rất an toàn", "Ổ đĩa đám mây nội địa Trung Quốc"),
        BloatwareItem("com.mipay.wallet", "Mi Wallet (Ví Xiaomi TQ)", "Nội địa TQ", "Cân nhắc", "Ví thanh toán & thẻ giao thông nội địa TQ"),
        BloatwareItem("com.xiaomi.payment", "Mi Coin Payment", "Nội địa TQ", "Rất an toàn", "Dịch vụ thanh toán Mi Coin"),
        BloatwareItem("com.miui.virtualsim", "Mi Roaming (SIM ảo)", "Nội địa TQ", "Rất an toàn", "Mua gói cước chuyển vùng quốc tế của Xiaomi"),
        BloatwareItem("com.xiaomi.vipaccount", "Cộng đồng Xiaomi TQ", "Nội địa TQ", "Rất an toàn", "Ứng dụng cộng đồng & tích điểm nội địa"),
        BloatwareItem("com.xiaomi.shop", "Xiaomi Mall (Cửa hàng TQ)", "Nội địa TQ", "Rất an toàn", "Ứng dụng mua sắm Xiaomi Trung Quốc"),
        BloatwareItem("com.xiaomi.youpin", "Xiaomi Youpin", "Nội địa TQ", "Rất an toàn", "Sàn thương mại điện tử Youpin"),

        // Media & Tiện ích tiếng Trung
        BloatwareItem("com.miui.video", "Mi Video (Bản China)", "Giải trí TQ", "Rất an toàn", "Trình xem video có nhiều tin tức & quảng cáo TQ"),
        BloatwareItem("com.miui.player", "Mi Music (Bản China)", "Giải trí TQ", "Rất an toàn", "Trình nghe nhạc tích hợp nhạc trực tuyến TQ"),
        BloatwareItem("com.duokan.reader", "Mi Reader (Đọc sách TQ)", "Giải trí TQ", "Rất an toàn", "Ứng dụng đọc truyện tiếng Trung"),
        BloatwareItem("com.android.browser", "Mi Browser (Trình duyệt TQ)", "Giải trí TQ", "Cân nhắc", "Trình duyệt mặc định nhiều tin TQ; nên cài Chrome trước"),
        BloatwareItem("com.miui.newhome", "Tin tức vuốt lên màn hình chính", "Giải trí TQ", "Rất an toàn", "Trang tin tức tiếng Trung khi vuốt lên từ màn hình chính"),
        BloatwareItem("com.mfashiongallery.emag", "Băng chuyền hình nền TQ", "Giải trí TQ", "Rất an toàn", "Tự đổi hình nền khoá kèm tin tức tiếng Trung"),
        BloatwareItem("com.miui.bugreport", "Báo cáo lỗi Xiaomi", "Hệ thống phụ", "Rất an toàn", "Gửi log lỗi về máy chủ Xiaomi"),
        BloatwareItem("com.miui.miservice", "Dịch vụ & Phản hồi", "Hệ thống phụ", "Rất an toàn", "Hỗ trợ khách hàng nội địa TQ"),
        BloatwareItem("com.sohu.inputmethod.sogou.xiaomi", "Bàn phím Sogou Xiaomi", "Bàn phím TQ", "Cân nhắc", "Bàn phím tiếng Trung; chỉ gỡ sau khi cài Gboard/Laban Key"),
        BloatwareItem("com.baidu.input_mi", "Bàn phím Baidu Xiaomi", "Bàn phím TQ", "Cân nhắc", "Bàn phím tiếng Trung; chỉ gỡ sau khi cài Gboard/Laban Key"),
        BloatwareItem("com.iflytek.inputmethod.miui", "Bàn phím iFlytek Xiaomi", "Bàn phím TQ", "Cân nhắc", "Bàn phím tiếng Trung; chỉ gỡ sau khi cài Gboard/Laban Key")
    )
}

import cn.zds.pocketledger.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

class PaymentSmoke {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        String header = "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注";
        String line = "2026-12-22 08:00:00,商户消费,食堂,\"咖啡,牛奶\",支出,¥12.34,余额,支付成功,2026122201,0001,";
        String fail = "2026-12-22 08:00:00,商户消费,食堂,面条,支出,¥21.00,余额,交易关闭,2026122202,0002,";
        BillPreview bill = BillImportKt.parseBill(("说明\n" + header + "\n" + line + "\n" + line + "\n" + fail).getBytes(StandardCharsets.UTF_8));
        check(bill.getRows().size() == 1 && bill.getSkipped() == 2, "WeChat rows and dedup");
        Entry expense = bill.getRows().get(0);
        check(expense.getCents() == 1234 && expense.getTitle().equals("咖啡,牛奶"), "exact CSV amount");
        String ali = "交易时间,交易分类,交易对方,商品说明,收/支,金额（元）,交易状态,交易订单号,商家订单号\n"
            + "2026-12-22 09:00:00,工资,公司,工资,收入,99.10,交易成功,2026122203,0003";
        check(BillImportKt.parseBill(ali.getBytes(Charset.forName("GB18030"))).getRows().get(0).getKind() == Kind.INCOME, "Alipay legacy encoding");
        var today = java.time.LocalDate.of(2026, 12, 22);
        ScreenDraft fromScreen = ScreenLedgerRulesKt.recognizeScreen("微信转账\n对方已收款\n¥ 1.00\n转账时间 2026年12月21日", today);
        check(fromScreen != null && fromScreen.getEntry().getCents() == 100 && fromScreen.getEntry().getKind() == Kind.TRANSFER && fromScreen.getFlow() == ScreenFlow.PAY
            && fromScreen.getEntry().getDate().equals("2026-12-21"), "recognize transfer on screen");
        ScreenDraft payment = ScreenLedgerRulesKt.recognizeScreen("支付宝\n支付成功\n12.30\n交易号 2026122208", today);
        check(payment != null && payment.getEntry().getId().equals(BillImportKt.paymentId("com.eg.android.AlipayGphone",
            Kind.EXPENSE, "2026122208")), "cross-source OCR dedup");
        check(ScreenLedgerRulesKt.recognizeScreen("转账详情\n待收款\n¥1.00", today) == null, "reject pending screen");
        check(ScreenLedgerRulesKt.recognizeScreen("支付成功\n¥1.00\n¥2.00", today) == null, "reject multiple screen amounts");
        check(ScreenLedgerRulesKt.recognizeScreen("聊天记录\n¥1.00", today) == null, "reject amount without state");
        ScreenDraft detail = ScreenLedgerRulesKt.recognizeScreen(
            "微信支付\n支付成功\n¥28.80\n实付金额\n¥28.80\n订单金额 ¥30.00\n优惠 ¥1.20\n商品说明 红烧牛肉面\n商户全称\n邻里食堂\n支付时间 2026-12-20 13:42:18\n付款方式 某银行储蓄卡",
            today);
        check(detail != null && detail.getEntry().getCents() == 2880 && detail.getEntry().getTitle().equals("微信支付 · 红烧牛肉面"), "prefer actual amount and product");
        check(detail.getPlatform().equals("微信支付") && detail.getFlow() == ScreenFlow.PAY
            && detail.getTransactionTime().equals("2026-12-20 13:42:18"), "review fields match the requested format");
        ScreenDraft meituan = ScreenLedgerRulesKt.recognizeScreen(
            "美团外卖\n订单详情\n订单状态 已完成\n香菇滑鸡饭 ×1\n柠檬茶 ×1\n配送费 ¥4\n商品总价 ¥25\n平台优惠 ¥7\n合计实付 ￥22.00\n下单时间 2026-12-22 12:18:00",
            today);
        check(meituan != null && meituan.getEntry().getCents() == 2200 && meituan.getEntry().getKind() == Kind.EXPENSE
            && meituan.getProduct().equals("香菇滑鸡饭、柠檬茶") && meituan.getPlatform().equals("美团"), "Meituan order and product lines");
        ScreenDraft goods = ScreenLedgerRulesKt.recognizeScreen(
            "支付宝\n账单详情\n交易状态交易成功\n货物名称双肩背包\n付款方式 余额宝\n实际付款 ￥１２９．００",
            today);
        check(goods != null && goods.getEntry().getCents() == 12900 && goods.getProduct().equals("双肩背包"), "Alipay OCR normalization and attached labels");
        ScreenDraft income = ScreenLedgerRulesKt.recognizeScreen("微信支付\n账单详情\n当前状态 交易成功\n+¥30.00\n服务名称 配送服务", today);
        check(income != null && income.getEntry().getKind() == Kind.INCOME && income.getFlow() == ScreenFlow.RECEIVE && income.getProduct().equals("配送服务"),
            "WeChat signed income with generic completed status");
        ScreenDraft refund = ScreenLedgerRulesKt.recognizeScreen("退款详情\n退款状态 退款成功\n原价 ¥59.00\n退款金额 5.00\n商品说明 咖啡券", today);
        check(refund != null && refund.getEntry().getKind() == Kind.REFUND && refund.getFlow() == ScreenFlow.RECEIVE && refund.getEntry().getCents() == 500,
            "Refund priority over original amount");
        check(ScreenLedgerRulesKt.readScreen("支付成功\n商品说明 小票", today) instanceof ScreenRead.Uncertain, "missing amount reason");
        check(ScreenLedgerRulesKt.recognizeScreen("美团\n待支付\n实付 ¥1.00", today) == null, "unpaid order excluded");
        ScreenDraft plainTitle = ScreenLedgerRulesKt.recognizeScreen(
            "美团\n老相机\n订单详情\n订单状态 已完成\n合计实付 ￥22.00\n支付方式 支付宝",
            today);
        check(plainTitle != null && plainTitle.getProduct().equals("老相机") &&
            plainTitle.getEntry().getTitle().equals("美团 · 老相机"), "unlabeled order title keeps order platform");
        check(plainTitle.getPlatform().equals("美团"), "identified platform is shown in review");
        check(plainTitle.getEntry().getCategory().isEmpty()
            && plainTitle.confirmed("购物").getCategory().equals("购物"), "category is set only by user confirmation");
        ScreenDraft inlineTitle = ScreenLedgerRulesKt.recognizeScreen("美团•老相机\n订单状态 已完成\n合计实付 ¥22.00", today);
        check(inlineTitle != null && inlineTitle.getEntry().getTitle().equals("美团 · 老相机"), "inline platform and title");
        ScreenDraft noProduct = ScreenLedgerRulesKt.recognizeScreen("美团\n订单详情\n商户名称 老相机商店\n订单状态 已完成\n合计实付 ¥22.00", today);
        check(noProduct != null && noProduct.getProduct() == null, "merchant name is not guessed as product");
        ScreenDraft strayStatus = ScreenLedgerRulesKt.recognizeScreen("美团\n订单详情\n商品说明 |当前状态\n订单状态 已完成\n实付 ¥10.74", today);
        check(strayStatus != null && strayStatus.getProduct() == null, "UI status label never becomes the item name");
        ScreenDraft joinedLabels = ScreenLedgerRulesKt.recognizeScreen(
            "美团\n订单状态 已完成\n商品微香机 门店:财富中心店 来源APP:美团\n实付 ¥10.74", today);
        check(joinedLabels != null && "微香机".equals(joinedLabels.getProduct()), "short attached product label separates branch and app");
        ScreenDraft splitLabels = ScreenLedgerRulesKt.recognizeScreen(
            "美团\n订单状态 已完成\n商 品\n老乡鸡\n门店 财富中心店\n商家名称 老乡鸡\n实付 ¥10.74", today);
        check(splitLabels != null && "老乡鸡".equals(splitLabels.getProduct()),
            "explicit product can match brand; separated OCR label");
        ScreenDraft aggregate = ScreenLedgerRulesKt.recognizeScreen(
            "美团\n订单状态 已完成\n商品金额 ¥30.00\n商品名称: 老乡鸡\n实付 ¥10.74", today);
        check(aggregate != null && "老乡鸡".equals(aggregate.getProduct()), "ignore product charge label");
        check(CaptureInboxKt.textEntries("早餐 12 元\n打车 18 元", today).size() == 2, "batch text from one input");
        check(CaptureInboxKt.textEntries(
            "支付宝\n支付成功\n商品 早餐\n¥12.00\n\n支付宝\n支付成功\n商品 打车\n¥18.00", today).size() == 2,
            "two pasted transaction details");
        var safeCapture = ScreenLedgerRulesKt.recognizeScreen(
            "微信支付\n支付成功\n商品 老乡鸡\n¥18.00\n交易时间 2026-12-22 09:00:00", today);
        var sameCapture = ScreenLedgerRulesKt.recognizeScreen(
            "微信支付\n支付成功\n商品 老乡鸡\n¥18.00\n交易时间 2026-12-22 09:00:00", today);
        check(CaptureInboxKt.captureKey(safeCapture).equals(CaptureInboxKt.captureKey(sameCapture)),
            "repeat screenshots receive the same stable ID");
        var impreciseCapture = ScreenLedgerRulesKt.recognizeScreen(
            "微信支付\n支付成功\n商品 老乡鸡\n¥18.00\n交易时间 2026-12-22 09:00", today);
        check(CaptureInboxKt.captureKey(impreciseCapture) == null, "minute-only screenshot held for review");
        System.out.println("Payment smoke tests passed");
    }
}

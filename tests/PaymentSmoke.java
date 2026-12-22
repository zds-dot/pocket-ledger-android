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
        Entry notification = PaymentNoticeListenerKt.noticeEntry("com.tencent.mm", "微信支付",
            "支付成功 ¥12.34\n交易单号：2026122201", "notice", 1797897600000L);
        check(notification != null && notification.getId().equals(expense.getId()), "cross-source reference match");
        check(PaymentNoticeListenerKt.noticeEntry("com.tencent.mm", "张三", "支付成功 ¥12.34", "next", 1797897600000L) == null, "chat ignored");
        check(PaymentNoticeListenerKt.noticeEntry("com.tencent.mm", "支付成功", "金额 ¥12.34 余额 ¥50", "next", 1797897600000L) == null, "ambiguous amount ignored");
        Entry transfer = PaymentNoticeListenerKt.noticeEntry("com.tencent.mm", "微信支付",
            "转账成功 ¥1.00", "friend-transfer", 1797897600000L);
        check(transfer != null && transfer.getKind() == Kind.TRANSFER && transfer.getCents() == 100, "completed transfer");
        check(LedgerKt.totals(java.util.List.of(transfer)).getBalance() == 0L, "transfer visible outside totals");
        check(PaymentNoticeListenerKt.noticeEntry("com.tencent.mm", "转账通知", "转账成功 ¥1.00 待收款",
            "pending", 1797897600000L) == null, "pending transfer not booked");
        check(PaymentNoticeListenerKt.noticeEntry("com.tencent.mm", "好友", "转账成功 ¥1.00",
            "chat", 1797897600000L) == null, "friend chat alone not booked");
        check(PaymentNoticeListenerKt.noticeEntry("com.eg.android.AlipayGphone", "转账成功", "¥1.00 已退回",
            "returned", 1797897600000L) == null, "returned transfer not booked as completed");
        var today = java.time.LocalDate.of(2026, 12, 22);
        Entry fromScreen = ScreenLedgerRulesKt.recognizeScreen("微信转账\n对方已收款\n¥ 1.00\n转账时间 2026年12月21日", today);
        check(fromScreen != null && fromScreen.getCents() == 100 && fromScreen.getKind() == Kind.TRANSFER
            && fromScreen.getDate().equals("2026-12-21"), "recognize transfer on screen");
        Entry payment = ScreenLedgerRulesKt.recognizeScreen("支付宝\n支付成功\n12.30\n交易号 2026122208", today);
        check(payment != null && payment.getId().equals(BillImportKt.paymentId("com.eg.android.AlipayGphone",
            Kind.EXPENSE, "2026122208")), "cross-source OCR dedup");
        check(ScreenLedgerRulesKt.recognizeScreen("转账详情\n待收款\n¥1.00", today) == null, "reject pending screen");
        check(ScreenLedgerRulesKt.recognizeScreen("支付成功\n¥1.00\n¥2.00", today) == null, "reject multiple screen amounts");
        check(ScreenLedgerRulesKt.recognizeScreen("聊天记录\n¥1.00", today) == null, "reject amount without state");
        System.out.println("Payment smoke tests passed");
    }
}

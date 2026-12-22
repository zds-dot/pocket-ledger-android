import cn.zds.pocketledger.*;
import java.time.LocalDate;
import java.util.List;

class LedgerSmoke {
    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }

    public static void main(String[] args) {
        LocalDate date = LocalDate.of(2026, 12, 22);
        List<Entry> three = LedgerKt.parseQuick("中午黄焖鸡25元，晚上打车18元，买了两瓶500ml洗发水76元。", date);
        check(three != null && three.size() == 3, "three expenses");
        check(three.get(0).getCategory().equals("餐饮"), "food");
        check(three.get(1).getCategory().equals("交通"), "transport");
        check(three.get(2).getCategory().equals("购物"), "shopping");
        check(LedgerKt.totals(three).getExpense() == 11900, "combined expense");
        List<Entry> mixed = LedgerKt.parseQuick("工资100.03元，昨天咖啡19.9元，退款咖啡0.05元，转账9元", date);
        check(mixed != null && mixed.size() == 4, "mixed kinds");
        check(mixed.get(1).getDate().equals("2026-12-21"), "relative date");
        check(LedgerKt.totals(mixed).getBalance() == 8018, "exact refund and transfer");
        check(LedgerKt.cents("1.234") == null && LedgerKt.cents("-2") == null, "invalid money");
        check(LedgerKt.parseQuick("打车0元", date) == null, "zero rejected");
        check(LedgerKt.parseQuick("付款失败23元", date) == null, "failed payment rejected");
        check(LedgerKt.parseQuick("咖啡25元奶茶", date) == null, "incomplete entry");
        LedgerPeriod year = new LedgerPeriod(2024, 0, 0);
        check(year.matches("2024-01-01") && year.matches("2024-12-31") && !year.matches("2025-01-01"), "full year scope");
        LedgerPeriod month = new LedgerPeriod(2024, 2, 0);
        check(month.matches("2024-02-29") && !month.matches("2024-03-01"), "full month scope");
        LedgerPeriod day = new LedgerPeriod(2024, 2, 29);
        check(day.matches("2024-02-29") && !day.matches("2024-02-28"), "single day scope");
        check(day.withYear(2025).getDay() == 28 && day.withMonth(0).getDay() == 0, "shorter or all month bounds");
        List<String> defaults = List.of("餐饮", "交通", "购物", "其他");
        List<String> changed = CategoryOrderKt.moveCategory(defaults, "餐饮", 2);
        check(changed.equals(List.of("交通", "购物", "餐饮", "其他")), "move category down");
        check(CategoryOrderKt.moveCategory(changed, "餐饮", 0).equals(defaults), "move category up");
        check(CategoryOrderKt.orderedCategories(List.of("餐饮", "购物", "宠物", "其他"), changed)
            .equals(List.of("购物", "餐饮", "其他", "宠物")), "preserve order with deleted and new categories");
        System.out.println("Ledger smoke tests passed");
    }
}

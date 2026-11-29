package com.sep490.bms.service.promotion;
import java.math.BigDecimal;
import java.util.*;

/** Mỗi mốc chi tiêu chỉ thưởng một lần, kể cả mốc cao nhất. */
public final class MonetaryMilestones {
    private MonetaryMilestones() {}
    // Hàm thuần: chỉ trả mốc cần cấp, không đọc/ghi DB. Không reset totalPaid sau khi thưởng.
    // issued có phần tử nghĩa là tier này đã được thưởng; trả danh sách rỗng dù total tiếp tục tăng.
    public static List<BigDecimal> due(BigDecimal total,BigDecimal threshold,List<BigDecimal> issued) {
        if(threshold.signum()<=0) throw new IllegalArgumentException("Milestone must be positive");
        return issued.isEmpty() && total.compareTo(threshold) >= 0 ? List.of(threshold) : List.of();
    }
}

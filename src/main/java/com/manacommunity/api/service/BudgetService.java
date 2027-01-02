package com.manacommunity.api.service;

import com.manacommunity.api.dto.BudgetAllocationRequest;
import com.manacommunity.api.model.BudgetAllocation;
import com.manacommunity.api.repository.BudgetAllocationRepository;
import com.manacommunity.common.enums.ExpenseCategory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

@Service
public class BudgetService {

    private final BudgetAllocationRepository budgetAllocationRepository;

    public BudgetService(BudgetAllocationRepository budgetAllocationRepository) {
        this.budgetAllocationRepository = budgetAllocationRepository;
    }

    public List<BudgetAllocation> getAllocations(String financialYear) {
        return budgetAllocationRepository.findByFinancialYearOrderByCategoryAsc(financialYear);
    }

    @Transactional
    public BudgetAllocation upsertAllocation(BudgetAllocationRequest request) {
        BudgetAllocation allocation = budgetAllocationRepository
                .findByFinancialYearAndCategory(request.getFinancialYear(), request.getCategory())
                .orElseGet(BudgetAllocation::new);
        allocation.setFinancialYear(request.getFinancialYear());
        allocation.setCategory(request.getCategory());
        allocation.setAllocatedAmount(request.getAllocatedAmount());
        if (allocation.getSpentAmount() == null) {
            allocation.setSpentAmount(BigDecimal.ZERO);
        }
        allocation.setNotes(request.getNotes());
        return budgetAllocationRepository.save(allocation);
    }

    public static String currentFinancialYearCode() {
        LocalDate today = LocalDate.now();
        int startYear = today.getMonthValue() >= 4 ? today.getYear() : today.getYear() - 1;
        return startYear + "-" + String.format("%02d", (startYear + 1) % 100);
    }

    public static ExpenseCategory mapCategory(String raw) {
        if (raw == null || raw.isBlank()) {
            return ExpenseCategory.MISCELLANEOUS;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace(' ', '_');
        try {
            return ExpenseCategory.valueOf(normalized);
        } catch (IllegalArgumentException ignored) {
            return ExpenseCategory.MISCELLANEOUS;
        }
    }

    @Transactional
    public void assertWithinBudgetAndConsume(Long communityId, String financialYear, ExpenseCategory category, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || category == null) {
            return;
        }
        budgetAllocationRepository.findByFinancialYearAndCategory(financialYear, category).ifPresent(alloc -> {
            BigDecimal nextSpent = (alloc.getSpentAmount() != null ? alloc.getSpentAmount() : BigDecimal.ZERO).add(amount);
            if (alloc.getAllocatedAmount() != null && nextSpent.compareTo(alloc.getAllocatedAmount()) > 0) {
                throw new IllegalStateException("Expense exceeds allocated budget for " + category.name() + " in " + financialYear);
            }
            alloc.setSpentAmount(nextSpent);
            budgetAllocationRepository.save(alloc);
        });
    }
}

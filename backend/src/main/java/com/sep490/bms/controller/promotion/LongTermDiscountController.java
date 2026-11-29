package com.sep490.bms.controller.promotion;

import java.util.List;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import com.sep490.bms.common.ApiResponse;
import com.sep490.bms.dto.promotion.*;
import com.sep490.bms.security.UserPrincipal;
import com.sep490.bms.service.promotion.LongTermDiscountService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController @RequiredArgsConstructor @PreAuthorize("hasRole('OWNER')")
@RequestMapping("/api/owner/long-term-discounts")
public class LongTermDiscountController {
    private final LongTermDiscountService service;
    @GetMapping public ApiResponse<List<LongTermDiscountResponse>> list(@AuthenticationPrincipal UserPrincipal owner) {
        return ApiResponse.success(service.list(owner));
    }
    @PostMapping public ResponseEntity<ApiResponse<LongTermDiscountResponse>> create(@AuthenticationPrincipal UserPrincipal owner,
            @Valid @RequestBody LongTermDiscountRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(service.create(owner,request)));
    }
    @PatchMapping("/{id}") public ApiResponse<LongTermDiscountResponse> update(@AuthenticationPrincipal UserPrincipal owner,
            @PathVariable Long id,@Valid @RequestBody LongTermDiscountUpdateRequest request) {
        return ApiResponse.success(service.update(owner,id,request));
    }
}

package com.sep490.bms.repository.promotion;

import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import com.sep490.bms.entity.promotion.PlayerLocationBalance;

/**
 * Tra cứu ví điểm của Player theo địa điểm.
 */
@Repository
public interface PlayerLocationBalanceRepository extends JpaRepository<PlayerLocationBalance, Long> {
    // Ví được nhận diện bằng cặp Player + Location, còn Long của JpaRepository là ID riêng của dòng ví.
    // Chưa có ví trả Optional.empty(); service quyết định chỉ hiện 0 hay tạo ví trong transaction có khóa.
    Optional<PlayerLocationBalance> findByPlayerIdAndLocationId(Long playerId, Long locationId);
    Page<PlayerLocationBalance> findByPlayerId(Long playerId, Pageable page);
}

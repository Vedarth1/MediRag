package com.medirag.appointment.dto;

import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreateSlotRequest {
    @jakarta.validation.constraints.NotNull
    @jakarta.validation.constraints.Future
    private LocalDateTime slotTime;
}

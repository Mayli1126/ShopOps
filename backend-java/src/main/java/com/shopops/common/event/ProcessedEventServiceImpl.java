package com.shopops.common.event;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

@Service
public class ProcessedEventServiceImpl implements ProcessedEventService {
    private final ProcessedEventMapper processedEventMapper;

    public ProcessedEventServiceImpl(ProcessedEventMapper processedEventMapper) {
        this.processedEventMapper = processedEventMapper;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public boolean tryMarkProcessed(String eventId, String consumerName) {
        if (eventId == null || eventId.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Missing required field: eventId",
                    Map.of("field", "eventId"));
        }
        if (consumerName == null || consumerName.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Missing required field: consumerName",
                    Map.of("field", "consumerName"));
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        ProcessedEventEntity entity = new ProcessedEventEntity();
        entity.setId(UuidV7.nextString());
        entity.setEventId(eventId);
        entity.setConsumerName(consumerName);
        entity.setProcessedAt(now);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        return processedEventMapper.insertIgnore(entity) > 0;
    }
}

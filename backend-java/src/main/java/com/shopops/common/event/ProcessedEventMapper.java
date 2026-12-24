package com.shopops.common.event;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ProcessedEventMapper extends BaseMapper<ProcessedEventEntity> {

    @Insert("INSERT IGNORE INTO processed_events (id, event_id, consumer_name, processed_at, created_at, updated_at) "
            + "VALUES (#{id}, #{eventId}, #{consumerName}, #{processedAt}, #{createdAt}, #{updatedAt})")
    int insertIgnore(ProcessedEventEntity entity);
}

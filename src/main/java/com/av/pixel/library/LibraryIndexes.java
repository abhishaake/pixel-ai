package com.av.pixel.library;

import com.av.pixel.dao.Generations;
import com.av.pixel.dao.ImageFlag;
import com.av.pixel.dao.LikeGenerationMap;
import com.av.pixel.dao.VideoEffectJob;
import com.av.pixel.help.HelpRequest;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.stereotype.Component;

/** Indexes for the items of the old app, for deleting them, and for help. Those of the new items are in JobStore. */
@Component
@Slf4j
@AllArgsConstructor
public class LibraryIndexes {

    private final MongoTemplate mongoTemplate;

    @EventListener(ApplicationReadyEvent.class)
    public void create () {
        ensure(Generations.class, new Index("userCode", Sort.Direction.ASC).on("_id", Sort.Direction.DESC));
        ensure(VideoEffectJob.class, new Index("userCode", Sort.Direction.ASC));
        ensure(LikeGenerationMap.class, new Index("generationId", Sort.Direction.ASC));
        ensure(ImageFlag.class, new Index("genId", Sort.Direction.ASC));
        ensure(HelpRequest.class, new Index("userCode", Sort.Direction.ASC).on("at", Sort.Direction.DESC));
        ensure(HelpRequest.class, new Index("at", Sort.Direction.ASC));
    }

    private void ensure (Class<?> type, Index index) {
        try {
            mongoTemplate.indexOps(type).ensureIndex(index);
        } catch (Exception e) {
            log.error("[CRITICAL] Index could not be created on {}: {}", type.getSimpleName(), e.getMessage());
        }
    }
}

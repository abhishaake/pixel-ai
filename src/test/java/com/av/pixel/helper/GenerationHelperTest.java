package com.av.pixel.helper;

import com.av.pixel.dao.Generations;
import com.av.pixel.repository.GenerationHistoryRepository;
import com.av.pixel.repository.GenerationsRepository;
import com.av.pixel.request.GenerateRequest;
import com.av.pixel.request.ideogram.ImageRequest;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GenerationHelperTest {

    @Test
    void aPictureRemembersItsCredits () {
        GenerationsRepository pictures = mock(GenerationsRepository.class);
        when(pictures.save(any(Generations.class))).thenAnswer(call -> {
            Generations saved = call.getArgument(0);
            // Written together with the picture, so there is no moment with only one of them
            assertEquals("v1:a", saved.getHold());
            saved.setId(new ObjectId());
            return saved;
        });
        Generations made = new GenerationHelper(pictures, mock(GenerationHistoryRepository.class), mock(MongoTemplate.class))
                .saveUserGeneration("P1", new GenerateRequest().setPrompt("a cat"), new ImageRequest(), List.of(), 10, null, "v1:a");
        assertEquals("v1:a", made.getHold());
    }
}

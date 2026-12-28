package com.av.pixel.controller.v2;

import com.av.pixel.auth.Authenticated;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.jobs.BetterWords;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.av.pixel.mapper.ResponseMapper.response;

/** Help with an own idea, before something is made from it. */
@RestController
@RequestMapping("/api/v2/ideas")
@AllArgsConstructor
public class IdeaController {

    private final BetterWords betterWords;

    /** @param model id of a model that people can choose. @param photo whether a photo is added to the idea */
    public record Idea (String words, String model, Boolean photo) {
    }

    public record Better (String words) {
    }

    @PostMapping("/better")
    @Authenticated
    public ResponseEntity<Response<Better>> better (UserDTO userDTO, @RequestBody Idea idea) {
        return response(new Better(betterWords.improve(userDTO.getCode(), idea.words(), idea.model(), Boolean.TRUE.equals(idea.photo()))), HttpStatus.OK);
    }
}

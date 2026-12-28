package com.av.pixel.controller.v2;

import com.av.pixel.auth.Authenticated;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.friends.Friends;
import com.av.pixel.request.v2.FriendRequest;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.av.pixel.mapper.ResponseMapper.response;

/** Bring a friend. */
@RestController
@RequestMapping("/api/v2/friend")
@AllArgsConstructor
public class FriendController {

    private final Friends friends;

    @GetMapping
    @Authenticated
    public ResponseEntity<Response<Friends.View>> read (UserDTO userDTO) {
        return response(friends.read(userDTO.getCode()), HttpStatus.OK);
    }

    @PostMapping
    @Authenticated
    public ResponseEntity<Response<Friends.View>> enter (UserDTO userDTO, @RequestBody FriendRequest request) {
        return response(friends.enter(userDTO.getCode(), request.getCode(), request.getDevice()), HttpStatus.OK);
    }
}

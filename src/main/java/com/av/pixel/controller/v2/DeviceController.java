package com.av.pixel.controller.v2;

import com.av.pixel.auth.Authenticated;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.notices.Devices;
import com.av.pixel.request.v2.DeviceRequest;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static com.av.pixel.mapper.ResponseMapper.response;

/** The phone of this session, and which messages it wants. Its address never stands in ours, because those get into logs. */
@RestController
@RequestMapping("/api/v2/devices")
@AllArgsConstructor
public class DeviceController {

    private final Devices devices;

    @PutMapping
    @Authenticated
    public ResponseEntity<Response<Devices.View>> save (UserDTO userDTO, @RequestBody DeviceRequest request) {
        return response(devices.save(userDTO.getCode(), userDTO.getAccessToken(), request), HttpStatus.OK);
    }

    @GetMapping
    @Authenticated
    public ResponseEntity<Response<Devices.View>> read (UserDTO userDTO) {
        return response(devices.read(userDTO.getCode(), userDTO.getAccessToken()), HttpStatus.OK);
    }

    @DeleteMapping
    @Authenticated
    public ResponseEntity<Response<Map<String, Object>>> delete (UserDTO userDTO) {
        devices.delete(userDTO.getAccessToken());
        return response(Map.of(), HttpStatus.OK);
    }
}

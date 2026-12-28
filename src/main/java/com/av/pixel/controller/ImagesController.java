package com.av.pixel.controller;

import com.av.pixel.auth.Authenticated;
import com.av.pixel.dto.GenerationsDTO;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.dto.VideoEffectConfigDTO;
import com.av.pixel.enums.PermissionEnum;
import com.av.pixel.exception.Error;
import com.av.pixel.helper.TransformUtil;
import com.av.pixel.request.GenerateRequest;
import com.av.pixel.request.GenerationsFilterRequest;
import com.av.pixel.request.ImageActionRequest;
import com.av.pixel.request.ImagePricingRequest;
import com.av.pixel.request.ImageReportRequest;
import com.av.pixel.request.UpdateImagePrivacyRequest;
import com.av.pixel.request.VideoEffectRequest;
import com.av.pixel.response.GenerationsFilterResponse;
import com.av.pixel.response.ImagePricingResponse;
import com.av.pixel.response.ImagePrivacyResponse;
import com.av.pixel.response.base.Response;
import com.av.pixel.response.VideoEffectJobCountResponse;
import com.av.pixel.service.GenerationsService;
import com.av.pixel.service.ImagePrivacyService;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import static com.av.pixel.mapper.ResponseMapper.response;

@RestController
@Slf4j
@AllArgsConstructor
@RequestMapping("/api/v1/images")
public class ImagesController {

    GenerationsService imagesService;
    ImagePrivacyService imagePrivacyService;

    @PostMapping("/filter")
    @Authenticated(permissions = PermissionEnum.ANY)
    public ResponseEntity<Response<GenerationsFilterResponse>> filterImages(
            UserDTO userDTO,
            @RequestBody GenerationsFilterRequest imageFilterRequest,
            @RequestParam(value = "includeVideoEffects", defaultValue = "false") boolean includeVideoEffects) {
        return response(imagesService.filterImages(userDTO, imageFilterRequest, includeVideoEffects), HttpStatus.OK);
    }

    @GetMapping("/pricing")
    @Authenticated
    public ResponseEntity<Response<ImagePricingResponse>> getPricing (UserDTO userDTO,
                                                                      @RequestBody ImagePricingRequest imageFilterRequest) {
        return response(imagesService.getPricing(imageFilterRequest), HttpStatus.OK);
    }

    @PostMapping("")
    @Authenticated(guests = false)
    public ResponseEntity<Response<GenerationsDTO>> generate (UserDTO userDTO, @RequestBody GenerateRequest generateRequest) {
        return response(imagesService.generate(userDTO, generateRequest,null), HttpStatus.CREATED);
    }

    @PostMapping(value = "/generate/v2")
    @Authenticated(guests = false)
    public ResponseEntity<Response<GenerationsDTO>> generate(
            UserDTO userDTO,
            @RequestParam(value = "body") String generateRequest,
            @RequestParam(value = "character_reference_images", required = false) MultipartFile file
    ) {
        GenerateRequest generateRequestObject = TransformUtil.fromJson(generateRequest, GenerateRequest.class);
        if(generateRequestObject == null) {
            throw new Error(HttpStatus.BAD_REQUEST, "Invalid request");
        }
        return response(imagesService.generate(userDTO, generateRequestObject, file), HttpStatus.CREATED);
    }

    @GetMapping("/effects")
    @Authenticated
    public ResponseEntity<Response<List<VideoEffectConfigDTO>>> getVideoEffects(
            UserDTO userDTO,
            @RequestParam(value = "excludeIntimate", defaultValue = "false") boolean excludeIntimate) {
        return response(imagesService.getVideoEffects(excludeIntimate), HttpStatus.OK);
    }

    @GetMapping("/effects/jobs/incomplete-count")
    @Authenticated
    public ResponseEntity<Response<VideoEffectJobCountResponse>> getIncompleteVideoEffectJobCount(UserDTO userDTO) {
        return response(imagesService.getIncompleteVideoEffectJobCount(userDTO.getCode()), HttpStatus.OK);
    }

    @PostMapping(value = "/generate/goenhance")
    @Authenticated(guests = false)
    public ResponseEntity<Response<GenerationsDTO>> generateVideoEffect(
            UserDTO userDTO,
            @RequestParam(value = "body") String request,
            @RequestParam(value = "reference_image") MultipartFile file
    ) {
        VideoEffectRequest videoEffectRequest = TransformUtil.fromJson(request, VideoEffectRequest.class);
        if (videoEffectRequest == null) {
            throw new Error(HttpStatus.BAD_REQUEST, "Invalid request");
        }
        return response(imagesService.generateVideoEffect(userDTO, videoEffectRequest, file), HttpStatus.CREATED);
    }

    /** Changes the numbers of somebody else and writes to that person, so not for guests, who cost nothing to make. */
    @Authenticated(guests = false)
    @PutMapping("/action")
    public ResponseEntity<Response<String>> performAction (UserDTO userDTO, @RequestBody ImageActionRequest imageActionRequest) {
        return response(imagesService.performAction(userDTO, imageActionRequest), HttpStatus.OK);
    }

    /** The public list is sorted by views, so guests do not count. */
    @Authenticated(guests = false)
    @PutMapping("/view")
    public ResponseEntity<Response<String>> addView (UserDTO userDTO, @RequestBody ImageActionRequest imageActionRequest) {
        return response(imagesService.addView(userDTO, imageActionRequest), HttpStatus.OK);
    }

    @Authenticated
    @PutMapping("/privacy")
    public ResponseEntity<Response<ImagePrivacyResponse>> updateImagePrivacy (
            UserDTO userDTO,
            @RequestBody UpdateImagePrivacyRequest request) {
        return response(imagePrivacyService.updateImagePrivacy(userDTO, request), HttpStatus.OK);
    }

    @Authenticated(permissions = PermissionEnum.ANY)
    @PostMapping("/report")
    public ResponseEntity<Response<String>> reportImage (UserDTO userDTO, @RequestBody ImageReportRequest imageReportRequest) {
        return response(imagesService.reportImage(userDTO, imageReportRequest), HttpStatus.OK);
    }
}

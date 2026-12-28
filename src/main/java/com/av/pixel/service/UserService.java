package com.av.pixel.service;

import com.av.pixel.dao.User;
import com.av.pixel.request.CodeSignInRequest;
import com.av.pixel.request.SignInRequest;
import com.av.pixel.response.SignInResponse;
import com.av.pixel.response.UserInfoResponse;

import java.util.List;
import java.util.Map;

public interface UserService {

    SignInResponse signIn(SignInRequest signInRequest);

    SignInResponse signInWithCode(CodeSignInRequest codeSignInRequest, String caller);

    String logout(String accessToken);

    UserInfoResponse getUserInfo (String accessToken);

    Map<String, User> getUserCodeVsUserMap (List<String> userCodes);
}

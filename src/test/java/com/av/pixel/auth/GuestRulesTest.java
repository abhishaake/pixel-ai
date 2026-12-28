package com.av.pixel.auth;

import com.av.pixel.controller.ImagesController;
import com.av.pixel.dao.User;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.exception.Error;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.request.GenerateRequest;
import com.av.pixel.request.ImageActionRequest;
import com.av.pixel.service.GenerationsService;
import com.av.pixel.service.ImagePrivacyService;
import com.av.pixel.service.UserTokenService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The AI work of the old apps has no safety checks, and guests cost nothing to make. So both are closed to them: that work, and what changes others. */
class GuestRulesTest {

    private final UserTokenService tokens = mock(UserTokenService.class);
    private final UserRepository users = mock(UserRepository.class);
    private final GenerationsService work = mock(GenerationsService.class);
    private ImagesController images;

    @BeforeEach
    void setUp () {
        AspectJProxyFactory proxy = new AspectJProxyFactory(new ImagesController(work, mock(ImagePrivacyService.class)));
        proxy.setProxyTargetClass(true);
        proxy.addAspect(new Interceptor(tokens, users));
        images = proxy.getProxy();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("token", "t");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        when(tokens.getUserFromToken("t")).thenReturn(new UserDTO().setCode("P1"));
    }

    @AfterEach
    void tearDown () {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void aGuestIsSentAwayBeforeAnyWork () {
        when(users.findByCodeAndDeletedFalse("P1")).thenReturn(new User().setCode("P1").setGuest(true));
        assertEquals(403, assertThrows(Error.class, () -> images.generate(new UserDTO(), new GenerateRequest())).getHttpStatus().value());
        assertEquals(403, assertThrows(Error.class, () -> images.generate(new UserDTO(), "{}", null)).getHttpStatus().value());
        assertEquals(403, assertThrows(Error.class, () -> images.generateVideoEffect(new UserDTO(), "{}", null)).getHttpStatus().value());
        assertEquals(403, assertThrows(Error.class, () -> images.performAction(new UserDTO(), new ImageActionRequest())).getHttpStatus().value());
        assertEquals(403, assertThrows(Error.class, () -> images.addView(new UserDTO(), new ImageActionRequest())).getHttpStatus().value());
        verifyNoInteractions(work);
        assertDoesNotThrow(() -> images.getVideoEffects(new UserDTO(), true));
    }

    @Test
    void somebodyWhoSignedInMayGoOn () {
        when(users.findByCodeAndDeletedFalse("P1")).thenReturn(new User().setCode("P1"));
        images.generate(new UserDTO(), new GenerateRequest());
        verify(work).generate(any(), any(), any());
    }

    @Test
    void aiWorkAndNumbersOfOthersAreClosedToGuests () {
        Set<String> closed = Arrays.stream(ImagesController.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(Authenticated.class) && !m.getAnnotation(Authenticated.class).guests())
                .map(m -> m.getName() + m.getParameterCount()).collect(Collectors.toCollection(TreeSet::new));
        assertEquals(new TreeSet<>(Set.of("generate2", "generate3", "generateVideoEffect3", "performAction2", "addView2")), closed);
    }
}

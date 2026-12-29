package com.av.pixel.controller.v2;

import com.av.pixel.accounts.Me;
import com.av.pixel.accounts.MeView;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.exception.Error;
import com.av.pixel.jobs.JobService;
import com.av.pixel.library.OldItems;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OldItemControllerTest {

    private final OldItems items = mock(OldItems.class);
    private final JobService jobs = mock(JobService.class);
    private final MeView views = mock(MeView.class);
    private final OldItemController controller = new OldItemController(items, jobs, views);
    private final UserDTO anna = new UserDTO().setCode("anna");

    @Test
    void deletingAnswersTheAccountAsItIsAfterwards () {
        Me me = mock(Me.class);
        Me withJob = mock(Me.class);
        Object job = Map.of("id", "1");
        when(views.of("anna")).thenReturn(me);
        when(jobs.current("anna")).thenReturn(job);
        when(me.with(job)).thenReturn(withJob);
        assertSame(withJob, controller.delete(anna, "old:1:1").getBody().getData());
        InOrder order = inOrder(items, views);
        order.verify(items).delete("anna", "old:1:1");
        order.verify(views).of("anna");
    }

    @Test
    void whatIsNotThereIsAnError () {
        doThrow(new Error(HttpStatus.NOT_FOUND, "x")).when(items).delete("anna", "old:1:2");
        assertThrows(Error.class, () -> controller.delete(anna, "old:1:2"));
        verifyNoInteractions(views);
    }
}

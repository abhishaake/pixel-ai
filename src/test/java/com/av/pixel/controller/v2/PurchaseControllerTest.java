package com.av.pixel.controller.v2;

import com.av.pixel.accounts.Me;
import com.av.pixel.accounts.MeJob;
import com.av.pixel.accounts.MeView;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.payments.ApplePurchases;
import com.av.pixel.payments.ApplePurchases.State;
import com.av.pixel.payments.ApplePurchases.Taken;
import com.av.pixel.request.v2.ApplePurchaseRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PurchaseControllerTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void theAnswerToTheApp () throws Exception {
        ApplePurchases purchases = mock(ApplePurchases.class);
        MeView meView = mock(MeView.class);
        MeJob jobs = mock(MeJob.class);
        when(purchases.take("P1", "signed")).thenReturn(new Taken(State.ADDED, 140));
        when(meView.of("P1")).thenReturn(new Me(150, 0, 0, "paid", 1, null, false, "store-id", null));
        when(jobs.current("P1")).thenReturn(Map.of("id", "a"));
        ApplePurchaseRequest request = new ApplePurchaseRequest();
        request.setSignedTransaction("signed");
        assertFalse(request.toString().contains("signed="), request::toString);

        var answer = new PurchaseController(purchases, meView, jobs).apple(new UserDTO().setCode("P1"), request);
        assertEquals(JSON.readTree("""
                {"state":"added","credits":140,"me":{"credits":150,"held":0,"freePictures":0,"who":"paid","consent":1,"guest":false,
                "storeId":"store-id","job":{"id":"a"}}}"""), JSON.valueToTree(answer.getBody().getData()));
    }
}

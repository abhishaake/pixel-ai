package com.av.pixel.request.v2;

import lombok.Data;

import java.util.List;

/** What somebody did, only as names from a fixed list. */
@Data
public class EventsRequest {

    List<String> names;
}

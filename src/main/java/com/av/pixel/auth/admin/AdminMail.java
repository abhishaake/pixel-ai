package com.av.pixel.auth.admin;

import com.av.pixel.exception.Error;
import com.av.pixel.service.SesEmailService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Mails to the people of the admin page. */
@Component
public class AdminMail {

    private final ObjectProvider<SesEmailService> mails;

    public AdminMail (ObjectProvider<SesEmailService> mails) {
        this.mails = mails;
    }

    /** @throws Error when the mail did not go out */
    public void send (String to, String subject, String html) {
        SesEmailService mail = mails.getIfAvailable();
        if (mail == null) {
            throw new Error(HttpStatus.BAD_GATEWAY, "This server cannot send mails");
        }
        mail.sendEmail(to, subject, html);
    }
}

package com.campusflow.recommendation;

import com.campusflow.auth.AccountService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class StudyPreferenceController {
    private final StudyPreferenceStore store;
    private final AccountService accounts;

    public StudyPreferenceController(StudyPreferenceStore store, AccountService accounts) {
        this.store = store;
        this.accounts = accounts;
    }

    @GetMapping("/api/user/recommendation-profile")
    StudyPreferenceProfile current(Authentication auth) {
        return store.current(accounts.current(auth.getName()).id);
    }
}

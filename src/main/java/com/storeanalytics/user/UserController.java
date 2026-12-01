package com.storeanalytics.user;

import com.storeanalytics.common.PageResponse;
import com.storeanalytics.user.UserDtos.CreateRequest;
import com.storeanalytics.user.UserDtos.ResetPasswordRequest;
import com.storeanalytics.user.UserDtos.Response;
import com.storeanalytics.user.UserDtos.UpdateRequest;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/users")
@PreAuthorize("hasRole('ENTERPRISE_ADMIN')")
public class UserController {

    private final UserService service;

    public UserController(UserService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Response create(@Valid @RequestBody CreateRequest request) {
        return service.create(request);
    }

    @GetMapping
    public PageResponse<Response> list(Pageable pageable) {
        return service.list(pageable);
    }

    @GetMapping("/{id}")
    public Response get(@PathVariable("id") Long id) {
        return service.get(id);
    }

    @PutMapping("/{id}")
    public Response update(@PathVariable("id") Long id, @Valid @RequestBody UpdateRequest request) {
        return service.update(id, request);
    }

    @PostMapping("/{id}/reset-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetPassword(@PathVariable("id") Long id, @Valid @RequestBody ResetPasswordRequest request) {
        service.resetPassword(id, request);
    }
}

package com.ledgerpay.auth.api.validation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

/**
 * A custom Bean Validation constraint: {@code @StrongPassword String password}.
 *
 * <p>An annotation only marks; {@code validatedBy} names the class that does the checking.
 * {@code message}, {@code groups} and {@code payload} are required by the Bean Validation
 * specification on every constraint annotation.
 */
@Documented
@Constraint(validatedBy = PasswordPolicyValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
public @interface StrongPassword {

    String message() default "must be a strong password";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}

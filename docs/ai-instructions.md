# Instructions given to the AI agent

## Note 1: commit workflow

> In geofence-alert the user commits manually; 


## Note 2: project and confirmed decisions

>
> Decisions the user confirmed on 2026-12-10:
> - JdbcTemplate everywhere, Flyway owns the schema (no JPA)
> - Stateless JWT; HMAC key from a mounted secret shared by both instances; long expiry
> - Reject observedAt beyond server now + skew as INVALID_TIMESTAMP; a point on the boundary is
>   inside (ST_Covers)
>
> Package layout (user's choice, 2026-12-11): classic layered "enterprise" layout, not
> package-by-feature config/(properties), controller/,
> dto/request|response, domain/, service/, database/{entity,repository,support}, security/,
> exception/, filter/, util/. All SQL in database/repository; controllers never import
> repositories. Rule tests live in test .../rules/R<n>…Test.
>


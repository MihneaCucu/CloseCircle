-- SCRUM-26 (T-06): scenarios of the development simulator.
-- The backend only records which scenario an owner/admin started and whether it should still run. The local
-- simulator (simulator/ in the repository) reads this state and sends the synthetic members' locations through
-- the normal upload route; nothing here writes locations. The routes are off unless SIMULATOR_ENABLED=true.
-- A scenario is COMPLETED once ends_at has passed; that state is derived when reading, so only RUNNING and
-- STOPPED are stored. member_ids keeps the members chosen at start, even if one later leaves the group.
CREATE TABLE simulator_scenarios (
    scenario_id UUID PRIMARY KEY,
    group_id UUID NOT NULL REFERENCES groups(group_id) ON DELETE CASCADE,
    scenario VARCHAR(40) NOT NULL,
    member_ids UUID[] NOT NULL,
    started_by UUID REFERENCES users(user_id) ON DELETE SET NULL,
    status VARCHAR(10) NOT NULL,
    started_at TIMESTAMPTZ NOT NULL,
    ends_at TIMESTAMPTZ NOT NULL,
    stopped_at TIMESTAMPTZ,
    CONSTRAINT simulator_scenarios_scenario_ck CHECK (scenario IN ('WALK', 'ZONE_CROSSING', 'BORDER_OSCILLATION',
        'POOR_ACCURACY', 'CONNECTION_LOSS', 'DELAYED_UPDATES', 'REVOCATION', 'TEMPORARY_EXPIRY')),
    CONSTRAINT simulator_scenarios_status_ck CHECK (status IN ('RUNNING', 'STOPPED')),
    CONSTRAINT simulator_scenarios_members_ck CHECK (cardinality(member_ids) BETWEEN 1 AND 10),
    CONSTRAINT simulator_scenarios_ends_ck CHECK (ends_at > started_at),
    CONSTRAINT simulator_scenarios_stopped_ck CHECK ((status = 'STOPPED') = (stopped_at IS NOT NULL))
);

-- A group's scenarios, newest first (list route and the "one running scenario per group" check).
CREATE INDEX simulator_scenarios_group_idx ON simulator_scenarios (group_id, started_at DESC, scenario_id DESC);

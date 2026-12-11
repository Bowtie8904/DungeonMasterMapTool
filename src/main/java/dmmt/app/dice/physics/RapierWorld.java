package dmmt.app.dice.physics;

import dmmt.app.dice.physics.RapierModule.Handle;
import dmmt.app.dice.physics.RapierModule.Wrapped;

/**
 * One Rapier physics world, driven through the raw module the way Rapier's TypeScript {@code World} drives it
 * ({@code @dimforge/rapier3d} {@code pipeline/world.ts}, {@code dynamics/rigid_body_set.ts},
 * {@code geometry/collider_set.ts}): the same raw calls with the same arguments, in the same order. Calls the TS layer
 * makes only to keep its own JS wrappers in sync (the {@code forEach...Handle} walks after a step or a restore) read
 * the engine without changing it, so they are left out.
 */
final class RapierWorld {
    /** Rapier's {@code RigidBodyType}. */
    static final int DYNAMIC = 0, FIXED = 1;
    /** Rapier's {@code CoefficientCombineRule}. */
    static final int AVERAGE = 0, MIN = 1, MULTIPLY = 2, MAX = 3;
    /** Rapier's {@code ActiveEvents.CONTACT_FORCE_EVENTS}. */
    static final int CONTACT_FORCE_EVENTS = 0b0010;
    private static final int ACTIVE_COLLISION_TYPES_DEFAULT = 15;
    private static final long ALL_GROUPS = 0xffff_ffffL;

    private final RapierModule m;
    private double gx, gy, gz;
    private int integrationParameters, islands, broadPhase, narrowPhase, bodies, colliders, impulseJoints, multibodyJoints,
            softBodies, ccdSolver, physicsPipeline, serializationPipeline, debugRenderPipeline;
    private final float[] scratch = new float[4];
    private final int scratchRef;

    /** {@code new World(gravity)}. */
    RapierWorld(RapierModule m, double gx, double gy, double gz) {
        this.m = m;
        this.gx = gx;
        this.gy = gy;
        this.gz = gz;
        integrationParameters = m.callI32("rawintegrationparameters_new");
        islands = m.callI32("rawislandmanager_new");
        broadPhase = m.callI32("rawbroadphase_new");
        narrowPhase = m.callI32("rawnarrowphase_new");
        bodies = m.callI32("rawrigidbodyset_new");
        colliders = m.callI32("rawcolliderset_new");
        impulseJoints = m.callI32("rawimpulsejointset_new");
        multibodyJoints = m.callI32("rawmultibodyjointset_new");
        softBodies = m.callI32("rawsoftbodyset_new");
        newPipelines();
        scratchRef = m.addHeapObject(scratch);
    }

    private RapierWorld(RapierModule m) {
        this.m = m;
        scratchRef = m.addHeapObject(scratch);
    }

    private void newPipelines() {
        ccdSolver = m.callI32("rawccdsolver_new");
        physicsPipeline = m.callI32("rawphysicspipeline_new");
        serializationPipeline = m.callI32("rawserializationpipeline_new");
        debugRenderPipeline = m.callI32("rawdebugrenderpipeline_new");
    }

    /** {@code World.restoreSnapshot(data)}: a new world identical to the one the snapshot was taken of. */
    static RapierWorld restore(RapierModule m, byte[] snapshot) {
        int deser = m.callI32("rawserializationpipeline_new");
        int raw = m.callI32("rawserializationpipeline_deserializeAll", deser, m.addHeapObject(snapshot));
        if (raw == 0) throw new IllegalStateException("Rapier could not restore a dice snapshot.");
        RapierWorld w = new RapierWorld(m);
        int g = m.callI32("rawdeserializedworld_takeGravity", raw);
        w.gx = m.callF32("rawvector_x", g);
        w.gy = m.callF32("rawvector_y", g);
        w.gz = m.callF32("rawvector_z", g);
        w.integrationParameters = m.callI32("rawdeserializedworld_takeIntegrationParameters", raw);
        w.islands = m.callI32("rawdeserializedworld_takeIslandManager", raw);
        w.broadPhase = m.callI32("rawdeserializedworld_takeBroadPhase", raw);
        w.narrowPhase = m.callI32("rawdeserializedworld_takeNarrowPhase", raw);
        w.bodies = m.callI32("rawdeserializedworld_takeBodies", raw);
        w.colliders = m.callI32("rawdeserializedworld_takeColliders", raw);
        w.softBodies = m.callI32("rawdeserializedworld_takeSoftBodies", raw);
        w.impulseJoints = m.callI32("rawdeserializedworld_takeImpulseJoints", raw);
        w.multibodyJoints = m.callI32("rawdeserializedworld_takeMultibodyJoints", raw);
        w.newPipelines();
        // The TS glue leaves the deserializer, the RawDeserializedWorld and the gravity vector to the GC; free them here.
        m.call("__wbg_rawvector_free", g, 0);
        m.call("__wbg_rawdeserializedworld_free", raw, 0);
        m.call("__wbg_rawserializationpipeline_free", deser, 0);
        return w;
    }

    void setGravity(double x, double y, double z) {
        gx = x;
        gy = y;
        gz = z;
    }

    /** {@code world.integrationParameters.<name> = value}. */
    void setParameter(String name, double value) {
        m.call("rawintegrationparameters_set_" + name, integrationParameters, value);
    }

    // ---- vectors and rotations (VectorOps.intoRaw / RotationOps.intoRaw) ----

    private int vector(double x, double y, double z) {
        return m.callI32("rawvector_new", x, y, z);
    }

    private int rotation(double x, double y, double z, double w) {
        return m.callI32("rawrotation_new", x, y, z, w);
    }

    private void freeVector(int ptr) {
        m.call("__wbg_rawvector_free", ptr, 0);
    }

    private void freeRotation(int ptr) {
        m.call("__wbg_rawrotation_free", ptr, 0);
    }

    // ---- bodies and colliders ----

    /** A collider description: what {@code ColliderDesc} holds for the tray's colliders (other fields at their defaults). */
    record ColliderSpec(double tx, double ty, double tz, double density, double friction, double restitution,
                        int frictionRule, int restitutionRule, int activeEvents, double contactForceEventThreshold) {
    }

    /** {@code world.createCollider(ColliderDesc.cuboid(hx, hy, hz)...)} without a parent body. */
    double createCuboid(double hx, double hy, double hz, ColliderSpec spec) {
        return createCollider(m.callI32("rawshape_cuboid", hx, hy, hz), spec, null);
    }

    /** {@code world.createCollider(ColliderDesc.convexHull(points)..., body)}; fails like the TS null check when no hull. */
    double createConvexHull(float[] points, ColliderSpec spec, Handle body) {
        int ptr = m.callI32("__wbindgen_export3", points.length * 4, 4);
        for (int i = 0; i < points.length; i++) m.memory().writeF32(ptr + 4 * i, points[i]);
        int shape = m.callI32("rawshape_convexHull", ptr, points.length);
        if (shape == 0) throw new IllegalStateException("no convex hull");
        return createCollider(shape, spec, body);
    }

    private double createCollider(int shape, ColliderSpec s, Handle parent) {
        int tra = vector(s.tx(), s.ty(), s.tz());
        int rot = rotation(0, 0, 0, 1);
        int com = vector(0, 0, 0);
        int inertia = vector(0, 0, 0);
        int frame = rotation(0, 0, 0, 1);
        int retptr = m.callI32("__wbindgen_add_to_stack_pointer", -16);
        double handle;
        try {
            m.call("rawcolliderset_createCollider", retptr, colliders, true, shape, tra, rot, 0 /* MassPropsMode.Density */, 0.0,
                com, inertia, frame, s.density(), s.friction(), s.restitution(), s.frictionRule(), s.restitutionRule(), false,
                ALL_GROUPS, ALL_GROUPS, ACTIVE_COLLISION_TYPES_DEFAULT, 0, s.activeEvents(), s.contactForceEventThreshold(), 0.0,
                parent != null, parent != null ? parent : 0, bodies);
            int some = m.memory().readInt(retptr);
            handle = some == 0 ? Double.NaN : Double.longBitsToDouble(m.memory().readLong(retptr + 8));
        } finally {
            m.call("__wbindgen_add_to_stack_pointer", 16);
        }
        m.call("__wbg_rawshape_free", shape, 0);
        freeVector(tra);
        freeRotation(rot);
        freeVector(com);
        freeVector(inertia);
        freeRotation(frame);
        return handle;
    }

    /** {@code world.createRigidBody(RigidBodyDesc.dynamic()...)} with the tray's settings; returns the body handle. */
    Handle createDynamicBody(double[] p, double[] q, double[] v, double[] w, double linearDamping, double angularDamping) {
        int tra = vector(p[0], p[1], p[2]);
        int rot = rotation(q[0], q[1], q[2], q[3]);
        int lv = vector(v[0], v[1], v[2]);
        int com = vector(0, 0, 0);
        int av = vector(w[0], w[1], w[2]);
        int inertia = vector(0, 0, 0);
        int frame = rotation(0, 0, 0, 1);
        double handle = m.callF64("rawrigidbodyset_createRigidBody", bodies, true, tra, rot, 1.0, 0.0, false, com, lv, av,
            inertia, frame, true, true, true, true, true, true, linearDamping, angularDamping, DYNAMIC,
            true /* canSleep */, false /* sleeping */, 0.0 /* softCcdPrediction */, true /* ccdEnabled */, 0, 0, 0);
        freeVector(tra);
        freeRotation(rot);
        freeVector(lv);
        freeVector(com);
        freeVector(av);
        freeVector(inertia);
        freeRotation(frame);
        return RapierModule.handle(handle);
    }

    /** {@code world.removeRigidBody(body)} (its colliders go with it). */
    void removeBody(Handle body) {
        m.call("rawrigidbodyset_remove", bodies, body, islands, colliders, softBodies, impulseJoints, multibodyJoints);
    }

    double[] translation(Handle body) {
        return read3("rawrigidbodyset_rbTranslation", body);
    }

    double[] rotation(Handle body) {
        return read4("rawrigidbodyset_rbRotation", body);
    }

    double[] linvel(Handle body) {
        return read3("rawrigidbodyset_rbLinvel", body);
    }

    double[] angvel(Handle body) {
        return read3("rawrigidbodyset_rbAngvel", body);
    }

    boolean isSleeping(Handle body) {
        return m.callI32("rawrigidbodyset_rbIsSleeping", bodies, body) != 0;
    }

    double mass(Handle body) {
        return m.callF32("rawrigidbodyset_rbMass", bodies, body);
    }

    Handle collider(Handle body, int at) {
        return RapierModule.handle(m.callF64("rawrigidbodyset_rbCollider", bodies, body, at));
    }

    void setLinvel(Handle body, double x, double y, double z, boolean wakeUp) {
        int vec = vector(x, y, z);
        m.call("rawrigidbodyset_rbSetLinvel", bodies, body, vec, wakeUp);
        freeVector(vec);
    }

    void setAngvel(Handle body, double x, double y, double z, boolean wakeUp) {
        int vec = vector(x, y, z);
        m.call("rawrigidbodyset_rbSetAngvel", bodies, body, vec, wakeUp);
        freeVector(vec);
    }

    void setBodyType(Handle body, int type, boolean wakeUp) {
        m.call("rawrigidbodyset_rbSetBodyType", bodies, body, type, wakeUp);
    }

    /** {@code world.getCollider(handle).translation()}. */
    double[] colliderTranslation(Handle collider) {
        int ref = m.addBorrowedObject(scratch);
        try {
            m.call("rawcolliderset_coTranslation", colliders, collider, ref);
        } finally {
            m.releaseBorrowed();
        }
        return new double[] {scratch[0], scratch[1], scratch[2]};
    }

    private double[] read3(String fn, Handle body) {
        int ref = m.addBorrowedObject(scratch);
        try {
            m.call(fn, bodies, body, ref);
        } finally {
            m.releaseBorrowed();
        }
        return new double[] {scratch[0], scratch[1], scratch[2]};
    }

    private double[] read4(String fn, Handle body) {
        int ref = m.addBorrowedObject(scratch);
        try {
            m.call(fn, bodies, body, ref);
        } finally {
            m.releaseBorrowed();
        }
        return new double[] {scratch[0], scratch[1], scratch[2], scratch[3]};
    }

    // ---- stepping, events, snapshots ----

    /** {@code world.step(eventQueue)} (no physics hooks). */
    void step(EventQueue queue) {
        int g = vector(gx, gy, gz);
        m.call("rawphysicspipeline_stepWithEvents", physicsPipeline, g, integrationParameters, islands, broadPhase,
            narrowPhase, bodies, colliders, softBodies, impulseJoints, multibodyJoints, ccdSolver, queue.ptr,
            m.addHeapObject(RapierModule.undefined()), m.addHeapObject(RapierModule.nullValue()),
            m.addHeapObject(RapierModule.nullValue()));
        freeVector(g);
    }

    /** {@code world.takeSnapshot()}. */
    byte[] takeSnapshot() {
        int g = vector(gx, gy, gz);
        int ref = m.callI32("rawserializationpipeline_serializeAll", serializationPipeline, g, integrationParameters, islands,
            broadPhase, narrowPhase, bodies, colliders, softBodies, impulseJoints, multibodyJoints);
        freeVector(g);
        return (byte[]) m.takeObject(ref);
    }

    /** {@code world.free()}. */
    void free() {
        m.call("__wbg_rawintegrationparameters_free", integrationParameters, 0);
        m.call("__wbg_rawislandmanager_free", islands, 0);
        m.call("__wbg_rawbroadphase_free", broadPhase, 0);
        m.call("__wbg_rawnarrowphase_free", narrowPhase, 0);
        m.call("__wbg_rawrigidbodyset_free", bodies, 0);
        m.call("__wbg_rawcolliderset_free", colliders, 0);
        m.call("__wbg_rawimpulsejointset_free", impulseJoints, 0);
        m.call("__wbg_rawmultibodyjointset_free", multibodyJoints, 0);
        m.call("__wbg_rawsoftbodyset_free", softBodies, 0);
        m.call("__wbg_rawccdsolver_free", ccdSolver, 0);
        m.call("__wbg_rawphysicspipeline_free", physicsPipeline, 0);
        m.call("__wbg_rawserializationpipeline_free", serializationPipeline, 0);
        m.call("__wbg_rawdebugrenderpipeline_free", debugRenderPipeline, 0);
        m.takeObject(scratchRef);
    }

    /** Rapier's {@code EventQueue} (auto-drained), with its contact force events. */
    static final class EventQueue {
        /** One contact force event: the two collider handles and the total force. */
        interface ContactForceListener {
            void onContactForce(Handle collider1, Handle collider2, double totalForceMagnitude);
        }

        private final RapierModule m;
        final int ptr;

        EventQueue(RapierModule m) {
            this.m = m;
            ptr = m.callI32("raweventqueue_new", true);
        }

        void drainContactForceEvents(ContactForceListener listener) {
            RapierModule.JsFunction f = args -> {
                int ev = ((Wrapped) args[0]).ptr();
                Handle c1 = RapierModule.handle(m.callF64("rawcontactforceevent_collider1", ev));
                Handle c2 = RapierModule.handle(m.callF64("rawcontactforceevent_collider2", ev));
                double force = m.callF32("rawcontactforceevent_total_force_magnitude", ev);
                m.call("__wbg_rawcontactforceevent_free", ev, 0);
                listener.onContactForce(c1, c2, force);
                return null;
            };
            int ref = m.addBorrowedObject(f);
            try {
                m.call("raweventqueue_drainContactForceEvents", ptr, ref);
            } finally {
                m.releaseBorrowed();
            }
        }

        void free() {
            m.call("__wbg_raweventqueue_free", ptr, 0);
        }
    }
}

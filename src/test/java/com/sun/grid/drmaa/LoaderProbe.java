/*
 * Copyright 2026 The drmaa-slurm-java authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.sun.grid.drmaa;

import java.util.Collections;
import org.ggf.drmaa.JobTemplate;
import org.ggf.drmaa.Session;
import org.ggf.drmaa.SessionFactory;

/**
 * Tiny main class used by subprocess tests so each run gets fresh native
 * library search state and fresh JVM system properties.
 */
public final class LoaderProbe {
    private LoaderProbe() {
    }

    public static void main(String[] args) throws Exception {
        Session session = SessionFactory.getFactory().getSession();
        System.out.println("SESSION_CLASS=" + session.getClass().getName());
        session.init(null);
        System.out.println("CONTACT=" + session.getContact());
        System.out.println("DRM=" + session.getDrmSystem());
        System.out.println("IMPL=" + session.getDrmaaImplementation());
        System.out.println("VERSION=" + session.getVersion());

        JobTemplate jt = session.createJobTemplate();
        jt.setEmail(Collections.singleton("probe@example.com"));
        jt.setBlockEmail(true);
        String[] wire = ((SessionImpl) session).nativeGetAttribute(
                ((JobTemplateImpl) jt).getId(), "drmaa_block_email");
        System.out.println("BLOCK_EMAIL_WIRE="
                + (wire != null && wire.length > 0 ? wire[0] : "null"));
        String[] emailWire = ((SessionImpl) session).nativeGetAttribute(
                ((JobTemplateImpl) jt).getId(), "drmaa_v_email");
        System.out.println("EMAIL_WIRE="
                + (emailWire != null && emailWire.length > 0 ? emailWire[0] : "null"));
        session.deleteJobTemplate(jt);
        session.exit();
    }
}

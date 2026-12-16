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

import org.ggf.drmaa.Session;
import org.ggf.drmaa.SessionFactory;

/**
 * Creates the DRMAA {@link Session} used by this binding.
 *
 * <p>This class has the same name and package as the service provider in the
 * SGE/Gridware Java DRMAA binding, so existing applications can replace
 * {@code drmaa.jar} with this jar without source changes.  The service is
 * registered in {@code META-INF/services/org.ggf.drmaa.SessionFactory}, which
 * lets {@link SessionFactory#getFactory()} find it automatically.</p>
 */
public class SessionFactoryImpl extends SessionFactory {
    private Session thisSession;

    /**
     * Creates a new factory.
     */
    public SessionFactoryImpl() {
    }

    /**
     * Returns the session for this factory.  Repeated calls return the same
     * session object, as required by the DRMAA Java binding.
     *
     * @return the DRMAA session
     */
    @Override
    public synchronized Session getSession() {
        if (thisSession == null) {
            thisSession = new SessionImpl();
        }
        return thisSession;
    }
}

package com.example.carwithin

import java.lang.reflect.Modifier
import org.junit.Assert.assertFalse
import org.junit.Test

class CarLifeSessionLockOrderTest {
    /** CarLifeLink 在 CMD 读线程上持 link 锁调用 onVideoInit，close() 持会话锁调用 link.stop()，两者不能都取锁。 */
    @Test
    fun videoInitCallbackDoesNotTakeTheSessionLock() {
        val session = Class.forName("com.example.carwithin.ProjectionService\$CarLifeSession", false, javaClass.classLoader)
        val int = Int::class.javaPrimitiveType
        val init = session.getDeclaredMethod("onVideoInit", int, int, int)
        assertFalse(Modifier.isSynchronized(init.modifiers))
    }
}

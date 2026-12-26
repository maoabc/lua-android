package mao.commons.jlua;


import androidx.annotation.NonNull;
import androidx.collection.LongSparseArray;

import java.io.Closeable;
import java.lang.ref.WeakReference;

/**
 * 包装c层的lua_State指针，默认不实现生命周期管理，
 * 需要处理生命周期需要继承实现子类来释放指针
 */
public class LuaState implements Closeable {

    //用于判断是否使用优化的native方法
    private static final boolean useCriticalNative = android.os.Build.VERSION.SDK_INT >= 29;  // API 29 = Android 10


    public static final int LUA_OK = 0;
    public static final int LUA_YIELD = 1;
    public static final int LUA_ERRRUN = 2;
    public static final int LUA_ERRSYNTAX = 3;
    public static final int LUA_ERRMEM = 4;
    public static final int LUA_ERRERR = 5;

    /*
     ** basic types
     */
    public static final int LUA_TNONE = (-1);

    public static final int LUA_TNIL = 0;
    public static final int LUA_TBOOLEAN = 1;
    public static final int LUA_TLIGHTUSERDATA = 2;
    public static final int LUA_TNUMBER = 3;
    public static final int LUA_TSTRING = 4;
    public static final int LUA_TTABLE = 5;
    public static final int LUA_TFUNCTION = 6;
    public static final int LUA_TUSERDATA = 7;
    public static final int LUA_TTHREAD = 8;

    public static final int LUA_NUMTYPES = 9;


    /* predefined references */
    public static final int LUA_NOREF = (-2);
    public static final int LUA_REFNIL = (-1);

    public static final int LUAI_MAXSTACK = LuaJNI.LUAI_MAXSTACK;
    public static final int LUA_REGISTRYINDEX = LuaJNI.LUA_REGISTRYINDEX;

    long ptr;

    private static final LongSparseArray<WeakReference<LuaState>> roots = new LongSparseArray<>();


    protected LuaState(long ptr) {
        this.ptr = ptr;
    }

    /**
     * 创建带生命管理的lua_state, 主动由close释放，finalize最后兜底可能没释放的
     *
     * @return
     */
    public static LuaState create() {
        final LuaState luaState;
        final long ptr = LuaJNI.newState0();
        if (useCriticalNative) {
            luaState = new FastLuaState(ptr) {
                @Override
                public void close() {
                    internalClose();
                }

                @Override
                protected void finalize() throws Throwable {
                    internalClose();
                }
            };
        } else {
            luaState = new LuaState(ptr) {
                @Override
                public void close() {
                    internalClose();
                }

                @Override
                protected void finalize() throws Throwable {
                    internalClose();
                }
            };
        }
        //记录所有根lua_state
        synchronized (roots) {
            roots.put(luaState.ptr, new WeakReference<>(luaState));
        }

        luaState.openLibs();
        return luaState;
    }

    /**
     * 栈顶是一个table或者函数, table需要包含java方法名及对应的lua回调函数,
     * 生成一个全新luaState用来调用回调函数
     *
     * @param luaState 主线程luaState
     * @return 新的线程对象
     */
    public static LuaState newCallbackContext(LuaState luaState) {
        final int type = luaState.type(-1);
        if (type != LuaState.LUA_TTABLE && type != LuaState.LUA_TFUNCTION) {
            throw new LuaException("not a table or function");
        }

        // 查找到根lua_state,回调上下文根据它判断是否需要释放资源
        synchronized (roots) {
            final WeakReference<LuaState> root = roots.get(LuaJNI.findRootThread0(luaState.ptr));
            if (root == null) {
                throw new LuaException("root lua_state closed");
            }

            //生成thread对象，同时把它设置为userdata的value
            final long ptr = LuaJNI.newContext0(luaState.ptr);
            final LuaState newL;
            if (useCriticalNative) {
                newL = new CallbackFastLuaState(root, ptr);
            } else {
                newL = new CallbackLuaState(root, ptr);
            }
            //栈底放入错误处理函数
            newL.pushCFunction(UtilFunctions.traceback());
            newL.insert(1);

            //现在用于回调的luaState栈底是错误处理函数，栈顶是回调函数或者table(table中多个回调函数）

            return newL;
        }
    }

    /**
     * 只简单包裹lua_state,不处理任何生命相关
     *
     * @param ptr c层的lua_state指针
     * @return
     */
    static LuaState wrap(long ptr) {
        if (ptr == 0) {
            throw new IllegalArgumentException("ptr is null");
        }
        if (useCriticalNative) {
            return new FastLuaState(ptr);
        }
        return new LuaState(ptr);
    }


    public void openLibs() {
        LuaJNI.openLibs0(ptr);
    }

    public int checkInt(int arg) {
        if (!isInteger(arg)) {
            throw new LuaException("Not a integer");
        }
        return toInt32(arg);
    }

    public long checkInt64(int arg) {
        if (!isInteger(arg)) {
            throw new LuaException("Not a integer");
        }
        return toInt64(arg);
    }

    public void pushClosure(CJFunction function, int n) {
        LuaJNI.pushClosure0(ptr, function.getCFunction(), n);
    }

    public void pushFunction(CJFunction function) {
        LuaJNI.pushClosure0(ptr, function.getCFunction(), 0);
    }


    public void pushCFunction(long funcPtr) {
        LuaJNI.pushClosure0(ptr, funcPtr, 0);
    }

    public void pushCClosure(long funcPtr, int n) {
        LuaJNI.pushClosure0(ptr, funcPtr, n);
    }

    public void remove(int idx) {
        LuaJNI.remove0(ptr, idx);
    }

    public void insert(int idx) {
        LuaJNI.rotate0(ptr, idx, 1);
    }

    public void rotate(int idx, int n) {
        LuaJNI.rotate0(ptr, idx, n);
    }

    public void pushInt32(int i) {
        LuaJNI.pushInteger0(ptr, i);
    }

    public void pushInt64(long i) {
        LuaJNI.pushInteger0(ptr, i);
    }


    public int toInt32(int idx) {
        return (int) LuaJNI.toInteger0(ptr, idx);
    }

    public long toInt64(int idx) {
        return LuaJNI.toInteger0(ptr, idx);
    }

    public boolean isInteger(int idx) {
        return LuaJNI.isInteger0(ptr, idx);
    }

    public void pushBoolean(boolean b) {
        LuaJNI.pushBoolean0(ptr, b);
    }

    public boolean toBoolean(int idx) {
        return LuaJNI.toBoolean0(ptr, idx);
    }

    public void pushNumber(double num) {
        LuaJNI.pushNumber0(ptr, num);
    }

    public double toNumber(int idx) {
        return LuaJNI.toNumber0(ptr, idx);
    }

    /**
     * 需要在栈底放入错误处理函数
     *
     * @param nargs    参数数量
     * @param nresults 返回值数量
     */
    public void call(int nargs, int nresults) {
        if (LuaJNI.pcall0(ptr, nargs, nresults, 1) != LUA_OK) {
            String traceback = "";
            if (isString(-1)) {
                traceback = toLString(-1);
            }
            throw new LuaException(traceback);
        }
    }

    public int pcall(int nargs, int nresults, int errfunc) {
        return LuaJNI.pcall0(ptr, nargs, nresults, errfunc);
    }

    public static int upValueIndex(int idx) {
        return LuaJNI.LUA_REGISTRYINDEX - idx;
    }

    /**
     * 把java对象放入lua栈
     * lua使用userdata存储java对象引入，然后元方法__gc中释放引用，
     * 这样java对象生命交给lua管理
     * 它不会做多余的事，只是标识这是java对象以及__gc中释放引用，
     * 其他操作需要后续添加元方法
     *
     * @param obj java对象
     */
    public void pushJavaObject(Object obj) {
        LuaJNI.pushJavaObject0(ptr, obj);
    }

    public Object toJavaObject(int idx) {
        return LuaJNI.toJavaObject0(ptr, idx);
    }

    public Object checkJavaObject(int idx) {
        if (!isJavaObject(idx)) {
            throw new LuaException("Not a java object");
        }
        return LuaJNI.toJavaObject0(ptr, idx);
    }

    public void pushString(@NonNull String str) {
        LuaJNI.pushString0(ptr, str);
    }

    public void pushBytes(@NonNull byte[] bytes) {
        LuaJNI.pushBytes0(ptr, bytes);
    }

    public void pushValue(int idx) {
        LuaJNI.pushValue0(ptr, idx);
    }

    public boolean isString(int idx) {
        return LuaJNI.isString0(ptr, idx);
    }

    public boolean isFunction(int idx) {
        return LuaJNI.type0(ptr, idx) == LUA_TFUNCTION;
    }

    public boolean isTable(int idx) {
        return LuaJNI.type0(ptr, idx) == LUA_TTABLE;
    }

    public void iterTable(TableIterator iterator) {
        pushNil();
        while (next(-2)) {
            if (iterator != null) iterator.iter(this);
            pop(1);
        }
    }

    public String checkString(int arg) {
        if (!isString(arg)) {
            throw new LuaException("Not a string");
        }
        return toLString(arg);
    }

    public byte[] checkRawString(int arg) {
        if (!isString(arg)) {
            throw new LuaException("Not a string");
        }
        return toRawString(arg);
    }

    public double checkNumber(int arg) {
        if (type(arg) != LUA_TNUMBER) {
            throw new LuaException("Not a number");
        }
        return toNumber(arg);
    }

    public String optString(int idx, String def) {
        if (type(idx) <= 0) {
            return def;
        }
        return checkString(idx);
    }

    public int optInt(int idx, int def) {
        if (type(idx) <= 0) {
            return def;
        }
        return checkInt(idx);
    }

    public boolean optBoolean(int idx, boolean def) {
        if (type(idx) <= 0) {
            return def;
        }
        return toBoolean(idx);
    }


    public int type(int idx) {
        return LuaJNI.type0(ptr, idx);
    }

    public String typeName(int type) {
        return LuaJNI.typeName0(ptr, type);
    }

    public void pushNil() {
        LuaJNI.pushNil0(ptr);
    }

    public boolean isNil(int idx) {
        return type(idx) == LUA_TNIL;
    }

    public String toLString(int idx) {
        return LuaJNI.toLString0(ptr, idx);
    }

    public void setTop(int idx) {
        LuaJNI.setTop0(ptr, idx);
    }

    public void pop(int n) {
        LuaJNI.setTop0(ptr, -n - 1);
    }

    public int getTop() {
        return LuaJNI.getTop0(ptr);
    }

    public boolean isJavaObject(int idx) {
        return LuaJNI.isJavaObject0(ptr, idx);
    }

    public void setTable(int idx) {
        LuaJNI.setTable0(ptr, idx);
    }

    public int getTable(int idx) {
        return LuaJNI.getTable0(ptr, idx);
    }

    public void rawSet(int idx) {
        LuaJNI.rawset0(ptr, idx);
    }

    public void rawGet(int idx) {
        LuaJNI.rawget0(ptr, idx);
    }

    public void getMetatable(int objIdx) {
        LuaJNI.getMetatable0(ptr, objIdx);
    }

    public void loadBuffer(String buf) {
        loadBuffer(buf, null);
    }

    public void loadBuffer(String buf, String name) {
        if (LuaJNI.loadBufferx0(ptr, buf.getBytes(), name, null) != LUA_OK) {
            throw new LuaException(checkString(-1));
        }
    }

    public void loadBytes(@NonNull byte[] buf, String name) {
        if (LuaJNI.loadBufferx0(ptr, buf, name, null) != LUA_OK) {
            throw new LuaException(checkString(-1));
        }
    }

    public void setGlobal(String global) {
        LuaJNI.setGlobal0(ptr, global);
    }

    public void getGlobal(String global) {
        LuaJNI.getGlobal0(ptr, global);
    }

    public int getI(int idx, int n) {
        return LuaJNI.getI0(ptr, idx, n);
    }

    public void setI(int idx, int n) {
        LuaJNI.setI0(ptr, idx, n);
    }

    public int getField(int idx, @NonNull String key) {
        return LuaJNI.getField0(ptr, idx, key);
    }

    public void setField(int idx, @NonNull String key) {
        LuaJNI.setField0(ptr, idx, key);
    }

    public void rawGetI(int idx, int n) {
        LuaJNI.rawGetI0(ptr, idx, n);
    }

    public void rawSetI(int idx, int n) {
        LuaJNI.rawSetI0(ptr, idx, n);
    }

    public boolean rawEqual(int idx1, int idx2) {
        return LuaJNI.rawEqual0(ptr, idx1, idx2);
    }

    public void newTable() {
        LuaJNI.createTable0(ptr, 0, 0);
    }

    public void newTable(int narr, int nrec) {
        LuaJNI.createTable0(ptr, narr, nrec);
    }

    public boolean next(int idx) {
        return LuaJNI.next0(ptr, idx);
    }

    public byte[] toRawString(int idx) {
        return LuaJNI.toRawString0(ptr, idx);
    }

    public void forceExit() {
        LuaJNI.exit0(ptr);
    }


    @Override
    public void close() {
    }

    public int ref(int t) {
        return LuaJNI.ref0(ptr, t);
    }

    public void unref(int t, int ref) {
        LuaJNI.unref0(ptr, t, ref);
    }

    public boolean isValid() {
        return ptr != 0;
    }

//    public final boolean isRootValid() {
//        if (ptr == 0) {
//            return false;
//        }
//        // 有问题,可能需要创建时把root对象放置好，这样能直接判断环境是否有效
//        // 这里如果root被释放，然后用其他线程去查找root会出错
//        // 所以创建时获得root才能保证正确，但是会额外增加wrap的开销感觉没必要
//        final long rootPtr = LuaJNI.findRootThread0(ptr);
//        final WeakReference<LuaState> root = roots.get(rootPtr);
//        if (root == null || root.get() == null || root.get().ptr == 0) {
//            return false;
//        }
//        return true;
//    }


    protected final void internalClose() {
        synchronized (this) {
            //删除记录的根lua_state
            synchronized (roots) {
                roots.remove(ptr);
            }
            if (ptr != 0) {
                LuaJNI.close0(ptr);
                ptr = 0;
            }
        }
    }

    // 栈操作相关方法使用CriticalNative进行加速
    private static class FastLuaState extends LuaState {

        protected FastLuaState(long ptr) {
            super(ptr);
        }

        @Override
        public final void pushClosure(CJFunction function, int n) {
            FastLuaJNI.pushClosure0(ptr, function.getCFunction(), n);
        }

        @Override
        public final void pushFunction(CJFunction function) {
            FastLuaJNI.pushClosure0(ptr, function.getCFunction(), 0);
        }


        @Override
        public final void pushCFunction(long funcPtr) {
            FastLuaJNI.pushClosure0(ptr, funcPtr, 0);
        }

        @Override
        public final void pushCClosure(long funcPtr, int n) {
            FastLuaJNI.pushClosure0(ptr, funcPtr, n);
        }

        @Override
        public final void remove(int idx) {
            FastLuaJNI.remove0(ptr, idx);
        }

        @Override
        public final void insert(int idx) {
            FastLuaJNI.rotate0(ptr, idx, 1);
        }

        public void rotate(int idx, int n) {
            FastLuaJNI.rotate0(ptr, idx, n);
        }

        @Override
        public final void pushInt32(int i) {
            FastLuaJNI.pushInteger0(ptr, i);
        }

        @Override
        public final void pushInt64(long i) {
            FastLuaJNI.pushInteger0(ptr, i);
        }

        @Override
        public final int toInt32(int idx) {
            return (int) FastLuaJNI.toInteger0(ptr, idx);
        }

        @Override
        public final long toInt64(int idx) {
            return FastLuaJNI.toInteger0(ptr, idx);
        }

        @Override
        public final boolean isInteger(int idx) {
            return FastLuaJNI.isInteger0(ptr, idx);
        }

        @Override
        public final void pushBoolean(boolean b) {
            FastLuaJNI.pushBoolean0(ptr, b);
        }

        @Override
        public final boolean toBoolean(int idx) {
            return FastLuaJNI.toBoolean0(ptr, idx);
        }

        @Override
        public final void pushNumber(double num) {
            FastLuaJNI.pushNumber0(ptr, num);
        }

        @Override
        public final double toNumber(int idx) {
            return FastLuaJNI.toNumber0(ptr, idx);
        }

        @Override
        public final void pushValue(int idx) {
            FastLuaJNI.pushValue0(ptr, idx);
        }

        @Override
        public final boolean isString(int idx) {
            return FastLuaJNI.isString0(ptr, idx);
        }

        @Override
        public final boolean isFunction(int idx) {
            return FastLuaJNI.type0(ptr, idx) == LUA_TFUNCTION;
        }

        @Override
        public final boolean isTable(int idx) {
            return FastLuaJNI.type0(ptr, idx) == LUA_TTABLE;
        }

        @Override
        public final int type(int idx) {
            return FastLuaJNI.type0(ptr, idx);
        }

        @Override
        public final void pushNil() {
            FastLuaJNI.pushNil0(ptr);
        }

        @Override
        public final void setTop(int idx) {
            FastLuaJNI.setTop0(ptr, idx);
        }

        @Override
        public final int getTop() {
            return FastLuaJNI.getTop0(ptr);
        }
    }


    // 更严格应该重写所有和底层指针相关的方法，根据root是否可用来提前检测，防止错误调用已退出的lua环境
    // 太麻烦还是自己保证
    private static class CallbackLuaState extends LuaState {
        private final WeakReference<LuaState> root;
        private int ref;

        protected CallbackLuaState(WeakReference<LuaState> root, long ptr) {
            super(ptr);
            this.root = root;
            //userdata 放入私有全局空间，通过ref索引管理它
            ref = ref(LuaJNI.LUA_REGISTRYINDEX);
        }

        @Override
        public boolean isValid() {
            return !(root.get() == null || root.get().ptr == 0);
        }

        @Override
        public void close() {
            synchronized (this) {
                if (ref != LuaState.LUA_NOREF) {
                    if (root.get() == null || root.get().ptr == 0) {//根luaState已经被释放则不用再处理
                        return;
                    }
                    unref(LuaJNI.LUA_REGISTRYINDEX, ref);
                    ref = LuaState.LUA_NOREF;
                }
            }
        }

        @Override
        protected void finalize() throws Throwable {
            close();
        }
    }

    private static class CallbackFastLuaState extends FastLuaState {
        private final WeakReference<LuaState> root;
        private int ref;

        protected CallbackFastLuaState(WeakReference<LuaState> root, long ptr) {
            super(ptr);
            this.root = root;
            //userdata 放入私有全局空间，通过ref索引管理它
            ref = ref(LuaJNI.LUA_REGISTRYINDEX);
        }

        @Override
        public boolean isValid() {
            return !(root.get() == null || root.get().ptr == 0);
        }

        @Override
        public void close() {
            synchronized (this) {
                if (ref != LuaState.LUA_NOREF) {
                    if (root.get() == null || root.get().ptr == 0) {//根luaState已经被释放则不用再处理
                        return;
                    }
                    unref(LuaJNI.LUA_REGISTRYINDEX, ref);
                    ref = LuaState.LUA_NOREF;
                }
            }
        }

        @Override
        protected void finalize() throws Throwable {
            close();
        }
    }

    public interface TableIterator {
        void iter(LuaState l);
    }
}

// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
// http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

//
//  IOSReference.m
//  JreEmulation
//
//  Created by Tom Ball on 8/15/13.
//

#import "IOSReference.h"

#include <CoreFoundation/CoreFoundation.h>
#include <dispatch/dispatch.h>
#include <objc/runtime.h>
#include <pthread.h>
#include <string.h>

#if TARGET_OS_MAC == 0
#import <UIKit/UIApplication.h>
#define SUPPORTS_SOFT_REFERENCES 1
#endif

#import "IOSClass.h"
#import "J2ObjC_source.h"
#import "java/lang/ref/PhantomReference.h"
#import "java/lang/ref/Reference.h"
#import "java/lang/ref/SoftReference.h"

#if __has_feature(objc_arc)
#error "IOSReference is not built with ARC"
#endif

// This class implements a variation on the design described in
// Mike Ash's "Zeroing Weak References in Objective-C" blog entry.
// Thanks, Mike, for your excellent article!
//
// http://mikeash.com/pyblog/friday-qa-2010-07-16-zeroing-weak-references-in-objective-c.html
//
// This design creates a subclass of a referent's class (one per
// referent type), then replaces the referent's class with it.
// These referent subclasses have a dealloc method that zeroes
// the reference's referent field, like iOS does for __weak
// references. They also have a release method that posts refs
// to their associated queues when they don't have other
// references.
//
// Note: only iOS provides low-memory notification support. Since
// the primary purpose of soft references is to support caching,
// and since iOS is the J2ObjC's primary target platform, on OS X
// soft references are never released. This shouldn't be an issue
// in practice, due to OS X virtual memory and the infrequent use
// of large caches in client code. The alternative of throwing an
// UnsupportedOperationException seems less useful.

@interface NSObject (JavaLangRefReferenceSwizzled)
- (void)JavaLangRefReference_original_dealloc;
- (void)JavaLangRefReference_original_release;
@end

/**
 * Associated-object observer for referents whose class cannot be dynamically subclassed.
 */
@interface IOSReferenceDeallocObserver : NSObject
/** Raw pointer identity of the observed referent, used solely as a map key during teardown. */
@property(nonatomic, readonly) const void *referentAddress;
/** Observed referent if still alive, or nil once deallocation has begun. */
@property(nonatomic, weak, readonly, nullable) id referent;
+ (instancetype)new NS_UNAVAILABLE;
/** Initializes an observer bound to the given live referent. */
- (instancetype)initWithReferent:(id)referent NS_DESIGNATED_INITIALIZER;
- (instancetype)init NS_UNAVAILABLE;
/** Registers a reference to be notified when the referent deallocates. */
- (void)addReference:(JavaLangRefReference *)reference;
/** Unregisters a previously registered reference. */
- (void)removeReference:(JavaLangRefReference *)reference;
/** Returns YES if any currently registered live reference is a SoftReference. */
- (BOOL)hasSoftReference;
/** Returns all currently live registered references and clears internal storage. */
- (NSArray<JavaLangRefReference *> *)takeLiveReferences;
@end

static void HandleObservedReferentDealloc(IOSReferenceDeallocObserver *observer);

@implementation IOSReferenceDeallocObserver {
  NSHashTable<JavaLangRefReference *> *_references;
}

- (instancetype)initWithReferent:(id)referent {
  self = [super init];
  if (self) {
    _referentAddress = (const void *)referent;
    _referent = referent;
    _references = [[NSHashTable alloc]
        initWithOptions:NSPointerFunctionsWeakMemory | NSPointerFunctionsObjectPointerPersonality
               capacity:1];
  }
  return self;
}

- (void)dealloc {
  HandleObservedReferentDealloc(self);
  [_references release];
  [super dealloc];
}

- (void)addReference:(JavaLangRefReference *)reference {
  [_references addObject:reference];
}

- (void)removeReference:(JavaLangRefReference *)reference {
  [_references removeObject:reference];
}

- (BOOL)hasSoftReference {
  for (JavaLangRefReference *reference in _references) {
    if ([reference isKindOfClass:[JavaLangRefSoftReference class]]) {
      return YES;
    }
  }
  return NO;
}

- (NSArray<JavaLangRefReference *> *)takeLiveReferences {
  NSArray<JavaLangRefReference *> *liveReferences = _references.allObjects;
  [_references removeAllObjects];
  return liveReferences;
}

@end

@implementation IOSReference

static void AssociateReferenceWithReferent(id referent, JavaLangRefReference *reference);
static bool EnsureReferentSubclass(id referent);
static void RemoveReferenceAssociation(const void *referent, JavaLangRefReference *reference);
static void RealReferentRelease(id referent);
static void ReferentSubclassDealloc(id self, SEL _cmd);
static void ReferentSubclassRelease(id self, SEL _cmd);
static IOSClass *ReferentSubclassGetClass(id self, SEL _cmd);
static void WhileLocked(void (^block)(void));
static CFMutableSetRef CreateReferentSet(void);
static bool ShouldUseAssociatedObjectTracking(Class cls);
static void RegisterObservedReference(id referent, JavaLangRefReference *reference);

// Global recursive mutux.
static pthread_mutex_t reference_mutex;

// Maps referents to sets of Reference instances that refer to them.
static CFMutableDictionaryRef weak_refs_map;

// Maps referent classes to their referent subclasses.
static CFMutableDictionaryRef referent_subclass_map;

// Set of all referent subclasses.
static CFMutableSetRef referent_subclasses;

// Maps associated-object-tracked referent addresses to non-retained observers.
static CFMutableDictionaryRef referent_observers;

// Cache of classes that use associated-object tracking instead of isa subclassing.
static CFMutableSetRef associated_tracking_classes;

// Set of all soft ref queue candidates. These are only released when
// the runtime is notified of a low memory condition.
static CFMutableSetRef soft_references;

static bool in_low_memory_cleanup;

// Key address for attaching IOSReferenceDeallocObserver to tracked referents.
static const char kDeallocObserverAssociationKey = 0;

+ (void)initReferent:(JavaLangRefReference *)reference {
  WhileLocked(^{
    id referent = (id)reference->referent_;
    if (!referent || IsTaggedPointer(referent) || IsConstantObject(referent)) {
      return;
    }
    Class referentClass = object_getClass(referent);
    if (ShouldUseAssociatedObjectTracking(referentClass) || !EnsureReferentSubclass(referent)) {
      RegisterObservedReference(referent, reference);
      return;
    }
    AssociateReferenceWithReferent(referent, reference);
  });
}

+ (nullable id)getReferent:(JavaLangRefReference *)reference {
  // Load under mutex to synchronize with deallocation; associated-object-tracked referents use
  // the observer's zeroing weak reference so a deallocating referent is never resurrected.
  __block id referent = nil;
  WhileLocked(^{
    const void *referentAddress = (const void *)reference->referent_;
    if (!referentAddress) {
      return;
    }
    IOSReferenceDeallocObserver *observer =
        (IOSReferenceDeallocObserver *)CFDictionaryGetValue(referent_observers, referentAddress);
    if (observer) {
      referent = observer.referent;
      return;
    }
    // Either subclass-tracked (synchronized by reference_mutex) or immortal.
    referent = JreLoadVolatileId(&reference->referent_);
  });
  return referent;
}

+ (void)clearReferent:(JavaLangRefReference *)reference {
  __block id referentToRelease = nil;
  WhileLocked(^{
    const void *referentAddress = (const void *)reference->referent_;
    // Clear referent_ first so any triggered deallocation sees this reference as cleared.
    JreAssignVolatileId(&reference->referent_, nil);
    if (!referentAddress) {
      return;
    }
    IOSReferenceDeallocObserver *observer =
        (IOSReferenceDeallocObserver *)CFDictionaryGetValue(referent_observers, referentAddress);
    if (observer) {
      [observer removeReference:reference];
      if ([reference isKindOfClass:[JavaLangRefSoftReference class]] &&
          ![observer hasSoftReference] && CFSetContainsValue(soft_references, referentAddress)) {
        referentToRelease = [(id)referentAddress retain];
        CFSetRemoveValue(soft_references, referentAddress);
      }
      return;
    }
    RemoveReferenceAssociation(referentAddress, reference);
  });
  [referentToRelease release];
}

+ (void)handleMemoryWarning:(nullable NSNotification *)notification {
  WhileLocked(^{
    in_low_memory_cleanup = true;
    CFMutableSetRef previousSoftReferences = soft_references;
    soft_references = CreateReferentSet();
    CFRelease(previousSoftReferences);
    in_low_memory_cleanup = false;
  });
}

+ (void)initialize {
  if (self == [IOSReference class]) {
    pthread_mutexattr_t mutexattr;
    pthread_mutexattr_init(&mutexattr);
    pthread_mutexattr_settype(&mutexattr, PTHREAD_MUTEX_RECURSIVE);
    pthread_mutex_init(&reference_mutex, &mutexattr);
    pthread_mutexattr_destroy(&mutexattr);

    weak_refs_map = CFDictionaryCreateMutable(NULL, 0, NULL, &kCFTypeDictionaryValueCallBacks);
    referent_subclasses = CreateReferentSet();
    referent_subclass_map =
        CFDictionaryCreateMutable(NULL, 0, NULL, &kCFTypeDictionaryValueCallBacks);
    referent_observers = CFDictionaryCreateMutable(nullptr, 0, nullptr, nullptr);
    associated_tracking_classes = CFSetCreateMutable(nullptr, 0, nullptr);
    soft_references = CreateReferentSet();

#ifdef SUPPORTS_SOFT_REFERENCES
    // Register for iOS low memory notifications, to clear pending soft references.
    [[NSNotificationCenter defaultCenter]
        addObserver:self
           selector:@selector(handleMemoryWarning:)
               name: UIApplicationDidReceiveMemoryWarningNotification
             object:nil];
#endif
  }
}

static CFMutableSetRef CreateReferentSet() {
  CFSetCallBacks referenceSetCallBacks = kCFTypeSetCallBacks;
  // Set equal callback to NULL to use pointer equality.
  referenceSetCallBacks.equal = NULL;
  // Set hash callback to NULL to compute hash codes by converting pointers to integers
  referenceSetCallBacks.hash = NULL;
  return CFSetCreateMutable(NULL, 0, &referenceSetCallBacks);
}

static void WhileLocked(void (^block)(void)) {
  pthread_mutex_lock(&reference_mutex);
  block();
  pthread_mutex_unlock(&reference_mutex);
}


// Returns the referent subclass for a referent, or nil if one hasn't
// been created for that type. Caller must hold the mutex.
static Class GetReferentSubclass(id obj) {
  Class cls = object_getClass(obj);
  while (cls && !CFSetContainsValue(referent_subclasses, cls)) {
    cls = class_getSuperclass(cls);
  }
  return cls;
}

// object_setClass() is not known to be safe on tagged pointers,
// the behavior is undoc. Unfortunately, there is no public API
// to know if a ptr is tagged. We can guess based on the class name but
// that would be slower.
//
// Over time the exact structure of tagging has changed and can change
// again in the future without warning and without recompilation of
// J2ObjC apps. We need to be robust to that at compile time.
// For all historical versions of the runtime the tagging has been indicated
// by either the MSB or LSB, and we don't care about the rest of the
// tag structure. MSB should always be safe and LSB is safe for aligned
// pointers, so we'll test both regardless of current compilation target
// unlike the actual runtime which uses more nuanced checks.
#if __OBJC2__ && __LP64__
#define TAG_MASK ((1ULL<<63) | 1ULL)
#else  // No tagged pointer support
#define TAG_MASK 0
#endif  // __OBJC2__ && __LP64__
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-objc-pointer-introspection"
static inline bool IsTaggedPointer(id obj) {
  return ((uintptr_t)obj & TAG_MASK) != 0;
}
#pragma clang diagnostic pop
#undef TAG_MASK

+ (BOOL)isTaggedPointer:(nullable id)pointer {
  return IsTaggedPointer(pointer);
}

// Returns true if an object is constant. The retain and release methods
// don't modify retain counts when they are NSUIntegerMax (or NSIntegerMax
// on some architectures), so the retainCount test in ReferentSubclassRelease
// won't work. The only constants in translated code are string constants
// and classes; since constants as reference referents do nothing in Java
// (since they are never GC'd), with this test they will do nothing in
// iOS as well.
//
// Note that we expect tagged pointers to also be "constant" in this test,
// but have an addition check above.
static inline bool IsConstantObject(id obj) {
  if ([obj isKindOfClass:[IOSClass class]] || obj == (id)kCFBooleanTrue ||
      obj == (id)kCFBooleanFalse) {
    return true;
  }
  NSUInteger retainCount = [obj retainCount];
  return retainCount == NSUIntegerMax || retainCount == NSIntegerMax;
}

/** Returns true if cls inherits from a CoreFoundation/Foundation bridged or cluster root class. */
static bool IsFoundationClusterClass(Class cls) {
  static CFSetRef clusterBaseClasses = nullptr;
  static dispatch_once_t onceToken;
  dispatch_once(&onceToken, ^{
    const void *classes[] = {
        [NSString class],     [NSValue class],
        [NSData class],       [NSArray class],
        [NSDictionary class], [NSSet class],
        [NSOrderedSet class], [NSDate class],
        [NSURL class],        [NSAttributedString class],
        [NSError class],      [NSCharacterSet class],
        [NSTimeZone class],   [NSLocale class],
        [NSCalendar class],
    };
    clusterBaseClasses =
        CFSetCreate(nullptr, classes, sizeof(classes) / sizeof(classes[0]), nullptr);
  });
  for (Class current = cls; current != Nil; current = class_getSuperclass(current)) {
    if (CFSetContainsValue(clusterBaseClasses, current)) {
      return true;
    }
  }
  return false;
}

/**
 * Returns true if cls must use an associated observer instead of dynamic isa subclassing
 * (toll-free bridged, private runtime, or KVO classes). Caller must hold reference_mutex.
 */
static bool ShouldUseAssociatedObjectTracking(Class cls) {
  if (!cls || class_isMetaClass(cls) || CFSetContainsValue(associated_tracking_classes, cls)) {
    return true;
  }
  if (CFDictionaryContainsKey(referent_subclass_map, cls) ||
      CFSetContainsValue(referent_subclasses, cls)) {
    return false;
  }
  const char *className = class_getName(cls);
  static const char kKVOPrefix[] = "NSKVONotifying_";
  bool requiresObserver = !className || className[0] == '_' ||
                          strncmp(className, kKVOPrefix, sizeof(kKVOPrefix) - 1) == 0 ||
                          IsFoundationClusterClass(cls);
  if (requiresObserver) {
    CFSetAddValue(associated_tracking_classes, cls);
  }
  return requiresObserver;
}

/**
 * Registers reference with an associated observer on referent, retaining referent in
 * soft_references for SoftReferences. Caller must hold reference_mutex.
 */
static void RegisterObservedReference(id referent, JavaLangRefReference *reference) {
  IOSReferenceDeallocObserver *observer =
      (IOSReferenceDeallocObserver *)CFDictionaryGetValue(referent_observers, referent);
  if (!observer) {
    observer = [[IOSReferenceDeallocObserver alloc] initWithReferent:referent];
    objc_setAssociatedObject(referent, &kDeallocObserverAssociationKey, observer,
                             OBJC_ASSOCIATION_RETAIN_NONATOMIC);
    CFDictionarySetValue(referent_observers, referent, observer);
    [observer release];
  }
  [observer addReference:reference];
  if ([reference isKindOfClass:[JavaLangRefSoftReference class]] && !in_low_memory_cleanup) {
    CFSetAddValue(soft_references, referent);
  }
}

/**
 * Clears and enqueues all live references registered with observer after referent deallocation.
 * Enqueueing runs outside reference_mutex to avoid lock-order inversions.
 */
static void HandleObservedReferentDealloc(IOSReferenceDeallocObserver *observer) {
  @autoreleasepool {
    __block NSArray<JavaLangRefReference *> *liveReferences = nil;
    WhileLocked(^{
      const void *referentAddress = observer.referentAddress;
      if (CFDictionaryGetValue(referent_observers, referentAddress) == (const void *)observer) {
        CFDictionaryRemoveValue(referent_observers, referentAddress);
      }
      liveReferences = [observer takeLiveReferences];
      for (JavaLangRefReference *reference in liveReferences) {
        JreAssignVolatileId(&reference->referent_, nil);
      }
    });
    for (JavaLangRefReference *reference in liveReferences) {
      [reference enqueue];
    }
  }
}

/**
 * Creates a dynamic subclass for cls with hooked dealloc, release, and java_getClass methods, or
 * returns Nil if cls cannot be dynamically subclassed.
 */
static Class CreateReferentSubclass(Class cls) {
  Method dealloc = class_getInstanceMethod(cls, @selector(dealloc));
  Method release = class_getInstanceMethod(cls, @selector(release));
  Method getClass = class_getInstanceMethod(cls, @selector(java_getClass));
  if (!dealloc || !release || !getClass) {
    return Nil;
  }
  NSString *newName = [NSString stringWithFormat:@"%s_ReferentSubclass", class_getName(cls)];
  Class subclass = objc_allocateClassPair(cls, newName.UTF8String, 0);
  if (!subclass) {
    return Nil;
  }
  class_addMethod(subclass, @selector(dealloc), (IMP)ReferentSubclassDealloc,
                  method_getTypeEncoding(dealloc));
  class_addMethod(subclass, @selector(release), (IMP)ReferentSubclassRelease,
                  method_getTypeEncoding(release));
  class_addMethod(subclass, @selector(java_getClass), (IMP)ReferentSubclassGetClass,
                  method_getTypeEncoding(getClass));
  objc_registerClassPair(subclass);
  return subclass;
}

/**
 * Ensures referent uses a dynamic subclass, or returns false if unavailable. Caller must hold
 * reference_mutex.
 */
static bool EnsureReferentSubclass(id referent) {
  if (GetReferentSubclass(referent)) {
    return true;
  }
  Class cls = object_getClass(referent);
  Class subclass = (Class)CFDictionaryGetValue(referent_subclass_map, cls);
  if (!subclass) {
    subclass = CreateReferentSubclass(cls);
    if (!subclass) {
      CFSetAddValue(associated_tracking_classes, cls);
      return false;
    }
    CFDictionaryAddValue(referent_subclass_map, cls, subclass);
    CFSetAddValue(referent_subclasses, subclass);
  }
  if (class_getSuperclass(subclass) == cls) {
    object_setClass(referent, subclass);
    return true;
  }
  return false;
}

// Returns the referent's original class. Caller must hold the mutex.
static Class GetRealSuperclass(id obj) {
  return class_getSuperclass(GetReferentSubclass(obj));
}


// Add an association between a referent and its reference. Because
// multiple references can share a referent, a reference set is used.
// Caller must hold the mutex.
static void AssociateReferenceWithReferent(id referent, JavaLangRefReference *reference) {
  CFMutableSetRef set = (CFMutableSetRef)CFDictionaryGetValue(weak_refs_map, referent);
  if (!set) {
    set = CFSetCreateMutable(NULL, 0, NULL);
    CFDictionarySetValue(weak_refs_map, referent, set);
    CFRelease(set);
  }
  CFSetAddValue(set, reference);
}


// Check if there is a SoftReference among a referent's references. Caller must
// hold the mutex.
static bool hasSoftReference(CFMutableSetRef set) {
  // CFSet doesn't have an interruptible iterator function.
  NSSet *setCopy = (ARCBRIDGE NSSet *) set;
  for (JavaLangRefReference *reference in setCopy) {
    if ([reference isKindOfClass:[JavaLangRefSoftReference class]]) {
      return true;
    }
  }
  return false;
}


// Remove the association between a referent and all of its references. Caller
// must hold the mutex
static void RemoveReferenceAssociation(const void *referent, JavaLangRefReference *reference) {
  CFMutableSetRef set = (CFMutableSetRef)CFDictionaryGetValue(weak_refs_map, referent);
  if (set) {
    CFSetRemoveValue(set, reference);
    if ([reference isKindOfClass:[JavaLangRefSoftReference class]] && !hasSoftReference(set)) {
      CFSetRemoveValue(soft_references, referent);
    }
  }
}

// Invoke a referent subclass's original release method.
static void RealReferentDealloc(id referent) {
  Class superclass = GetRealSuperclass(referent);
  IMP superDealloc = class_getMethodImplementation(superclass, @selector(dealloc));
  ((void (*)(id, SEL))superDealloc)(referent, @selector(dealloc));
}


typedef struct PhantomRefsContext {
  int num;
  id *refs;
} PhantomRefsContext;

static void ClearAndMaybeQueueReference(const void *value, void *context) {
  JavaLangRefReference *reference = (JavaLangRefReference *)value;
  PhantomRefsContext *ctx = (PhantomRefsContext *)context;
  // Clear the referent field.
  JreAssignVolatileId(&reference->referent_, nil);
  // Queue the reference unless it is a phantom.
  if ([reference isKindOfClass:[JavaLangRefPhantomReference class]]) {
    ctx->refs[ctx->num++] = reference;
  } else {
    [reference enqueue];
  }
}

// Dealloc method for referent subclasses, which directly calls the
// original class's dealloc method. Normally "[super dealloc]" isn't
// permissible with ARC, but in this case it's actually invoking a
// delegate object's dealloc method (which won't invoke super-dealloc).
static void ReferentSubclassDealloc(id self, SEL _cmd) {
  WhileLocked(^{
    CFMutableSetRef set = (CFMutableSetRef)CFDictionaryGetValue(weak_refs_map, self);
    if (set) {
      int count = (int)CFSetGetCount(set);
      CFMutableSetRef setCopy = CFSetCreateMutableCopy(NULL, count, set);
      PhantomRefsContext phantomRefsCtx;
      phantomRefsCtx.num = 0;
      id phantomRefs[count];
      phantomRefsCtx.refs = phantomRefs;
      CFSetApplyFunction(setCopy, ClearAndMaybeQueueReference, &phantomRefsCtx);

      // Real dealloc.
      RealReferentDealloc(self);
      // Remove reference associations.
      CFDictionaryRemoveValue(weak_refs_map, self);

      // Queue all phantom references.
      for (int i = 0; i < phantomRefsCtx.num; i++) {
        [phantomRefsCtx.refs[i] enqueue];
      }
      CFRelease(setCopy);
    }
  });
}


// Invoke a referent subclass's original release method.
static void RealReferentRelease(id referent) {
  Class superclass = GetRealSuperclass(referent);
  IMP superRelease = class_getMethodImplementation(superclass, @selector(release));
  ((void (*)(id, SEL))superRelease)(referent, @selector(release));
}


// Release method for referent subclasses, which directly calls the
// original class's release method. If the instance would be
// deallocated when this function returns, it is added to its
// associated reference queue, if any.
static void ReferentSubclassRelease(id self, SEL _cmd) {
  WhileLocked(^{
    if ([self retainCount] == 1 && !in_low_memory_cleanup) {
      CFMutableSetRef set = (CFMutableSetRef)CFDictionaryGetValue(weak_refs_map, self);
      if (set && hasSoftReference(set)) {
        // referent is softly reachable. Save it from deallocation.
        CFSetAddValue(soft_references, self);
      }
    }
    RealReferentRelease(self);
  });
}

// Override getClass in the subclass so that it returns the IOSClass for the
// original class of the referent.
static IOSClass *ReferentSubclassGetClass(id self, SEL _cmd) {
  __block Class realSuperclass;
  WhileLocked(^{
    realSuperclass = GetRealSuperclass(self);
  });
  return IOSClass_fromClass(realSuperclass);
}

@end

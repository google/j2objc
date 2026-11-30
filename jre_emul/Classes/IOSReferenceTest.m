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
//  IOSReferenceTest.m
//  JreEmulation
//
//

#import "IOSReference.h"

#import <Foundation/Foundation.h>
#import <XCTest/XCTest.h>
#include <dispatch/dispatch.h>
#include <objc/runtime.h>

#import "IOSClass.h"
#import "NSObject+JavaObject.h"
#import "NSString+JavaString.h"
#import "java/lang/ref/ReferenceQueue.h"
#import "java/lang/ref/SoftReference.h"
#import "java/lang/ref/WeakReference.h"

/** Returns a heap-allocated non-constant NSString exceeding tagged-pointer length. */
static NSString *CreateHeapString(NSInteger index) {
  return [NSString stringWithFormat:@"non-constant-heap-string-value-%032ld", (long)index];
}

// Unit tests for IOSClass.
@interface IOSReferenceTest : XCTestCase
@end


@implementation IOSReferenceTest

- (void)testTaggedPointerDetection {
  // Attempt to be a tripwire if tagged pointers change in unexpected ways.
  // Unfortunately, this also requires us to assume we know we can create
  // tagged pointers in certain ways.
  NSString *taggedString = [NSString stringWithCString:"x"];
  XCTAssertTrue([IOSReference isTaggedPointer:taggedString]);

  NSNumber *taggedNumber = [NSNumber numberWithShort:1];
  XCTAssertTrue([IOSReference isTaggedPointer:taggedNumber]);
}

- (void)testConstantStringWeakReferenceRetainsReferentAndSupportsClear {
  NSString *constantString = @"constant-string-referent";
  JavaLangRefWeakReference<NSString *> *weakRef = nil;
  @autoreleasepool {
    weakRef = new_JavaLangRefWeakReference_initWithId_(constantString);
  }
  XCTAssertIdentical([weakRef get], constantString);
  [weakRef clear];
  XCTAssertNil([weakRef get]);
  [weakRef release];
}

- (void)testTaggedPointerStringWeakReferenceRetainsReferent {
  NSString *taggedString = [NSString stringWithFormat:@"a"];
  XCTAssertTrue([IOSReference isTaggedPointer:taggedString]);
  JavaLangRefWeakReference<NSString *> *weakRef = nil;
  @autoreleasepool {
    weakRef = new_JavaLangRefWeakReference_initWithId_(taggedString);
  }
  XCTAssertEqualObjects([weakRef get], @"a");
  [weakRef release];
}

- (void)assertQueuedWeakRefWithFactory:(id (^)(void))factory
                 expectDynamicSubclass:(bool)expectSubclass
                            verifyLive:(void (^)(id referent))verifyLive {
  JavaLangRefReferenceQueue *queue = new_JavaLangRefReferenceQueue_init();
  JavaLangRefWeakReference *weakRef = nil;
  @autoreleasepool {
    id referent = factory();
    Class originalClass = object_getClass(referent);
    weakRef =
        new_JavaLangRefWeakReference_initWithId_withJavaLangRefReferenceQueue_(referent, queue);
    XCTAssertIdentical([weakRef get], referent);
    XCTAssertEqual(object_getClass(referent) != originalClass, expectSubclass);
    verifyLive(referent);
    XCTAssertNil([queue poll]);
  }
  XCTAssertNil([weakRef get]);
  XCTAssertIdentical([queue poll], weakRef);
  [weakRef release];
  [queue release];
}

- (void)testHeapStringWeakReferenceClearsAndEnqueuesOnDealloc {
  [self
      assertQueuedWeakRefWithFactory:^{
        NSString *heapString = CreateHeapString(1);
        XCTAssertFalse([IOSReference isTaggedPointer:heapString]);
        return heapString;
      }
      expectDynamicSubclass:false
      verifyLive:^(NSString *heapString) {
        XCTAssertIdentical([heapString java_getClass], NSString_class_());
        // Exercising fastestEncoding and formatting verifies toll-free bridging remains intact.
        XCTAssertNotEqual(heapString.fastestEncoding, (NSStringEncoding)0);
        XCTAssertEqualObjects(([NSString stringWithFormat:@"%@", heapString]), heapString);
      }];
}

- (void)testURLWeakReferenceClearsAndEnqueuesOnDealloc {
  [self
      assertQueuedWeakRefWithFactory:^{
        return [NSURL URLWithString:@"https://example.com/referent-path"];
      }
      expectDynamicSubclass:false
      verifyLive:^(NSURL *referentURL) {
        XCTAssertEqualObjects(referentURL.host, @"example.com");
      }];
}

- (void)testHeapStringSoftReferenceSurvivesAutoreleaseAndClearsOnMemoryWarning {
  JavaLangRefReferenceQueue<NSString *> *queue = new_JavaLangRefReferenceQueue_init();
  JavaLangRefSoftReference<NSString *> *softRef = nil;
  @autoreleasepool {
    @autoreleasepool {
      NSString *heapString = CreateHeapString(3);
      softRef =
          new_JavaLangRefSoftReference_initWithId_withJavaLangRefReferenceQueue_(heapString, queue);
      XCTAssertIdentical([softRef get], heapString);
    }
    XCTAssertEqualObjects([softRef get], CreateHeapString(3));
    XCTAssertNil([queue poll]);
  }
  [IOSReference handleMemoryWarning:nil];
  XCTAssertNil([softRef get]);
  XCTAssertIdentical([queue poll], softRef);
  [softRef release];
  [queue release];
}

- (void)testHeapStringSoftReferenceReleasesReferentWhenCleared {
  JavaLangRefWeakReference<NSString *> *weakRef = nil;
  JavaLangRefSoftReference<NSString *> *softRef = nil;
  @autoreleasepool {
    @autoreleasepool {
      NSString *heapString = CreateHeapString(4);
      weakRef = new_JavaLangRefWeakReference_initWithId_(heapString);
      softRef = new_JavaLangRefSoftReference_initWithId_(heapString);
    }
    XCTAssertEqualObjects([weakRef get], CreateHeapString(4));
    XCTAssertEqualObjects([softRef get], CreateHeapString(4));
  }
  [softRef clear];
  XCTAssertNil([softRef get]);
  XCTAssertNil([weakRef get]);
  [softRef release];
  [weakRef release];
}

- (void)testMultipleHeapStringWeakReferencesClearAndEnqueueIndependently {
  JavaLangRefReferenceQueue<NSString *> *queue = new_JavaLangRefReferenceQueue_init();
  JavaLangRefWeakReference<NSString *> *clearedRef = nil;
  JavaLangRefWeakReference<NSString *> *activeRef = nil;
  @autoreleasepool {
    NSString *heapString = CreateHeapString(5);
    clearedRef =
        new_JavaLangRefWeakReference_initWithId_withJavaLangRefReferenceQueue_(heapString, queue);
    activeRef =
        new_JavaLangRefWeakReference_initWithId_withJavaLangRefReferenceQueue_(heapString, queue);
    XCTAssertIdentical([clearedRef get], heapString);
    XCTAssertIdentical([activeRef get], heapString);
    [clearedRef clear];
    XCTAssertNil([clearedRef get]);
    XCTAssertIdentical([activeRef get], heapString);
    XCTAssertNil([queue poll]);
  }
  XCTAssertNil([activeRef get]);
  XCTAssertIdentical([queue poll], activeRef);
  XCTAssertNil([queue poll]);
  [clearedRef release];
  [activeRef release];
  [queue release];
}

- (void)testStandardJavaObjectUsesDynamicSubclassAndClearsOnDealloc {
  [self
      assertQueuedWeakRefWithFactory:^{
        return [[[NSObject alloc] init] autorelease];
      }
      expectDynamicSubclass:true
      verifyLive:^(NSObject *referent) {
        XCTAssertIdentical([referent java_getClass], NSObject_class_());
      }];
}

- (void)testConcurrentHeapStringWeakReferenceOperations {
  dispatch_queue_t concurrentQueue = dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0);
  dispatch_apply(4, concurrentQueue, ^(size_t worker) {
    for (NSInteger iteration = 0; iteration < 50; iteration++) {
      JavaLangRefWeakReference<NSString *> *weakRef = nil;
      @autoreleasepool {
        NSString *heapString = CreateHeapString((NSInteger)worker * 100 + iteration);
        weakRef = new_JavaLangRefWeakReference_initWithId_(heapString);
        XCTAssertIdentical([weakRef get], heapString);
        if (iteration % 2 == 0) {
          [weakRef clear];
          XCTAssertNil([weakRef get]);
        }
      }
      XCTAssertNil([weakRef get]);
      [weakRef release];
    }
  });
}

@end

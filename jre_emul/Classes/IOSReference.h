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
//  IOSReference.h
//  JreEmulation
//
//  Created by Tom Ball on 8/15/13.
//

#ifndef _IOSREFERENCE_H_
#define _IOSREFERENCE_H_

#import <Foundation/Foundation.h>

@class JavaLangRefReference;

NS_ASSUME_NONNULL_BEGIN

/**
 * Native runtime support for java.lang.ref.Reference subclasses, tracking referent lifetime via
 * dynamic subclassing or an associated deallocation observer for non-subclassable classes.
 */
@interface IOSReference : NSObject

/** Registers reference to observe its current referent's lifetime. */
+ (void)initReferent:(JavaLangRefReference *)reference;

/** Returns the referent if it is still alive, or nil if it has been cleared or deallocated. */
+ (nullable id)getReferent:(JavaLangRefReference *)reference;

/** Clears reference's referent pointer and unregisters it from referent lifetime tracking. */
+ (void)clearReferent:(JavaLangRefReference *)reference;

/** Releases softly reachable referents in response to a low-memory notification. */
+ (void)handleMemoryWarning:(nullable NSNotification *)notification;

/** Returns YES if pointer is encoded as an Objective-C tagged pointer. */
+ (BOOL)isTaggedPointer:(nullable id)pointer;

@end

NS_ASSUME_NONNULL_END

#endif // _IOSREFERENCE_H_
